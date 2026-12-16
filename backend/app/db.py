"""SQLite storage for accounts, sessions, quota and payments.

One process, one connection, one lock: the API runs a single uvicorn worker (the job store is in memory too),
so serialising writes here is simpler and safer than connection pooling. Schema changes go in MIGRATIONS and
are applied in order on startup, tracked with PRAGMA user_version, so an existing database is never rebuilt.
"""
import sqlite3
import threading
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Iterator, Optional

from . import config

MIGRATIONS = [
    # 1: accounts, sign-in codes, sessions, trials, quota, idempotency, payments, subscriptions
    """
    CREATE TABLE users (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        name TEXT,
        phone TEXT UNIQUE,
        email TEXT UNIQUE,
        phone_verified INTEGER NOT NULL DEFAULT 0,
        email_verified INTEGER NOT NULL DEFAULT 0,
        plan_chosen TEXT,
        created_at REAL NOT NULL,
        deleted_at REAL
    );
    CREATE TABLE otp_codes (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        target TEXT NOT NULL,
        channel TEXT NOT NULL,
        purpose TEXT NOT NULL,
        code_hash TEXT NOT NULL,
        created_at REAL NOT NULL,
        expires_at REAL NOT NULL,
        attempts INTEGER NOT NULL DEFAULT 0,
        consumed_at REAL
    );
    CREATE INDEX otp_target ON otp_codes(target, purpose, created_at);
    CREATE TABLE sessions (
        token_hash TEXT PRIMARY KEY,
        user_id INTEGER NOT NULL REFERENCES users(id),
        device_id TEXT,
        created_at REAL NOT NULL,
        last_seen REAL NOT NULL,
        revoked INTEGER NOT NULL DEFAULT 0
    );
    CREATE INDEX sessions_user ON sessions(user_id);
    CREATE TABLE trials (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        user_id INTEGER,
        device_id TEXT,
        started_at REAL NOT NULL
    );
    CREATE INDEX trials_user ON trials(user_id);
    CREATE INDEX trials_device ON trials(device_id);
    CREATE TABLE checks (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        user_id INTEGER NOT NULL,
        created_at REAL NOT NULL
    );
    CREATE INDEX checks_user ON checks(user_id, created_at);
    CREATE TABLE idempotency (
        user_id INTEGER NOT NULL,
        key TEXT NOT NULL,
        job_id TEXT NOT NULL,
        created_at REAL NOT NULL,
        PRIMARY KEY (user_id, key)
    );
    CREATE TABLE payments (
        tran_id TEXT PRIMARY KEY,
        user_id INTEGER,
        plan TEXT NOT NULL,
        amount REAL NOT NULL,
        currency TEXT NOT NULL,
        status TEXT NOT NULL,
        val_id TEXT,
        created_at REAL NOT NULL,
        paid_at REAL
    );
    CREATE INDEX payments_user ON payments(user_id);
    CREATE TABLE subscriptions (
        user_id INTEGER PRIMARY KEY,
        plan TEXT NOT NULL,
        expires_at REAL NOT NULL,
        last_tran_id TEXT
    );
    """,
]

_lock = threading.RLock()
_conn: Optional[sqlite3.Connection] = None
_path: Optional[str] = None


def _open(path: str) -> sqlite3.Connection:
    if path != ":memory:":
        Path(path).parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    if path != ":memory:":
        conn.execute("PRAGMA journal_mode = WAL")
    _migrate(conn)
    return conn


def _migrate(conn: sqlite3.Connection):
    version = conn.execute("PRAGMA user_version").fetchone()[0]
    for i in range(version, len(MIGRATIONS)):
        conn.executescript("BEGIN;" + MIGRATIONS[i] + f"; PRAGMA user_version = {i + 1}; COMMIT;")


def conn() -> sqlite3.Connection:
    """The shared connection, (re)opened if config.DB_PATH changed (tests point it at a temp file)."""
    global _conn, _path
    with _lock:
        if _conn is None or _path != config.DB_PATH:
            if _conn is not None:
                _conn.close()
            _conn, _path = _open(config.DB_PATH), config.DB_PATH
        return _conn


def init():
    conn()


def close():
    global _conn, _path
    with _lock:
        if _conn is not None:
            _conn.close()
        _conn, _path = None, None


@contextmanager
def tx() -> Iterator[sqlite3.Connection]:
    """A write transaction. Holding the lock makes read-check-write sequences (quota, payments) atomic."""
    with _lock:
        c = conn()
        c.execute("BEGIN IMMEDIATE")
        try:
            yield c
        except BaseException:
            c.execute("ROLLBACK")
            raise
        c.execute("COMMIT")


def one(sql: str, *args) -> Optional[sqlite3.Row]:
    with _lock:
        return conn().execute(sql, args).fetchone()


def all_rows(sql: str, *args) -> list[sqlite3.Row]:
    with _lock:
        return conn().execute(sql, args).fetchall()


def now() -> float:
    """Single clock for every timestamp, so tests can move time by patching this."""
    return time.time()
