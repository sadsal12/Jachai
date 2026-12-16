import logging
import os
import tempfile
from contextlib import asynccontextmanager
from functools import partial

from typing import Callable, Optional

from fastapi import BackgroundTasks, Depends, FastAPI, File, Header, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware

from . import (__version__, auth, classifier, config, db, docs_portal, entitlements, hoax_matcher, jobs,
               media_pipeline, mock, ocr, payments, text_check)
from .auth import Caller
from .schemas import JobCreated, Result, TextRequest

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
log = logging.getLogger("jachai")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    problems = config.check_startup()
    for p in problems:
        log.error("config: %s", p)
    if problems:
        raise RuntimeError("Refusing to start in production: " + "; ".join(problems))
    db.init()
    hoax_matcher.entries()
    ocr.status()
    if not config.MOCK_MODE and config.ENABLE_ML and not os.getenv("TESTING"):
        classifier.load_in_background()  # pre-warm so the first judge's request isn't the slow one
    log.info("ready: mock=%s ml=%s", config.MOCK_MODE, config.ENABLE_ML)
    yield


app = FastAPI(
    title="Jachai verification API",
    version=__version__,
    lifespan=lifespan,
    docs_url="/api/docs",
    redoc_url="/api/redoc",
)
# The Android app doesn't need CORS; this only lets the listed web pages call the API from a browser.
app.add_middleware(CORSMiddleware, allow_origins=config.CORS_ORIGINS, allow_methods=["GET", "POST"],
                   allow_headers=["Authorization", "Content-Type", "Idempotency-Key", "X-Jachai-Device"])
app.include_router(docs_portal.router)
app.include_router(auth.router)
app.include_router(entitlements.router)
app.include_router(payments.router)


def _caller(caller: Optional[Caller] = Depends(auth.optional_user)) -> Optional[Caller]:
    if caller is None and config.REQUIRE_AUTH:
        auth.fail(401, "login_required")
    return caller


def _charge(caller: Optional[Caller], key: Optional[str], create_job: Callable[[], str]) -> str:
    """Counts the check against the caller's plan (402 when the free checks are used up)."""
    if caller is None:  # only when REQUIRE_AUTH is off (local experiments)
        return create_job()
    return entitlements.charge_check(caller.id, key, create_job)


@app.get("/health")
def health():
    return {
        "status": "ok",
        "version": __version__,
        "mock_mode": config.MOCK_MODE,
        "engines": {"visual": classifier.status(), "ocr": ocr.status(), "hoax_db": hoax_matcher.status()},
    }


@app.post("/verify/media", response_model=JobCreated, status_code=202)
async def verify_media(background: BackgroundTasks, file: UploadFile = File(...),
                       caller: Optional[Caller] = Depends(_caller),
                       idempotency_key: Optional[str] = Header(None)):
    kind = media_pipeline.detect_kind(file.content_type, file.filename)
    if kind is None:
        raise HTTPException(415, f"Unsupported file type: {file.content_type or file.filename}")

    if config.MOCK_MODE:
        return JobCreated(job_id=_charge(caller, idempotency_key, lambda: mock.submit(kind)))

    suffix = os.path.splitext(file.filename or "")[1] or (".mp4" if kind == "video" else ".jpg")
    limit = config.MAX_UPLOAD_MB * 1024 * 1024
    size = 0
    with tempfile.NamedTemporaryFile(delete=False, suffix=suffix, prefix="jachai_") as tmp:
        while chunk := await file.read(1 << 20):
            size += len(chunk)
            if size > limit:
                tmp.close()
                os.remove(tmp.name)
                raise HTTPException(413, f"File larger than {config.MAX_UPLOAD_MB} MB")
            tmp.write(chunk)
    if size == 0:
        os.remove(tmp.name)
        raise HTTPException(400, "Empty file")

    created: list[jobs.Job] = []

    def create() -> str:
        created.append(jobs.store.create(kind))
        return created[0].id

    try:
        job_id = _charge(caller, idempotency_key, create)
    except HTTPException:
        os.remove(tmp.name)
        raise
    if not created:  # a repeated request: the first upload's job is already running
        os.remove(tmp.name)
        return JobCreated(job_id=job_id)
    job = created[0]
    background.add_task(jobs.run_job, job,
                        work=partial(media_pipeline.analyze_media, tmp.name, kind),
                        fallback=partial(media_pipeline.fallback_media, tmp.name, kind),
                        cleanup_path=tmp.name)
    log.info("job %s: %s %.1f KB", job.id, kind, size / 1024)
    return JobCreated(job_id=job.id)


@app.post("/verify/text", response_model=JobCreated, status_code=202)
async def verify_text(body: TextRequest, background: BackgroundTasks,
                      caller: Optional[Caller] = Depends(_caller),
                      idempotency_key: Optional[str] = Header(None)):
    if not body.text.strip():
        raise HTTPException(400, "Empty text")
    if config.MOCK_MODE:
        return JobCreated(job_id=_charge(caller, idempotency_key, lambda: mock.submit("text")))
    created: list[jobs.Job] = []

    def create() -> str:
        created.append(jobs.store.create("text"))
        return created[0].id

    job_id = _charge(caller, idempotency_key, create)
    if created:
        background.add_task(jobs.run_job, created[0],
                            work=partial(text_check.check_claim, body.text),
                            fallback=text_check.fallback_claim)
    return JobCreated(job_id=job_id)


@app.get("/result/{job_id}", response_model=Result)
def result(job_id: str):
    if config.MOCK_MODE:
        return mock.result(job_id)
    job = jobs.store.get(job_id)
    if job is None:
        raise HTTPException(404, "Unknown or expired job_id")
    if job.status == "pending":
        return {"job_id": job.id, "status": "pending", "kind": job.kind}
    return {**(job.result or {}), "job_id": job.id, "status": job.status, "kind": job.kind}
