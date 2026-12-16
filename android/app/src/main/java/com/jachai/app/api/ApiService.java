package com.jachai.app.api;

import okhttp3.MultipartBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.Header;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.Query;

/** See docs/API_CONTRACT.md. The bearer token and device id are added by ApiClient's interceptor. */
public interface ApiService {

    @GET("health")
    Call<ApiModels.Health> health();

    // ---------------------------------------------------------------- checks

    /** {@code idempotencyKey}: the same key for retries of one check, so a double tap is charged once. */
    @Multipart
    @POST("verify/media")
    Call<ApiModels.JobCreated> verifyMedia(@Part MultipartBody.Part file, @Header("Idempotency-Key") String idempotencyKey);

    @POST("verify/text")
    Call<ApiModels.JobCreated> verifyText(@Body ApiModels.TextRequest body, @Header("Idempotency-Key") String idempotencyKey);

    @GET("result/{job_id}")
    Call<ApiModels.Result> result(@Path("job_id") String jobId);

    // ---------------------------------------------------------------- account

    @POST("auth/signup/start")
    Call<ApiModels.SignupStarted> signupStart(@Body ApiModels.SignupRequest body);

    @POST("auth/signup/resend")
    Call<ApiModels.SignupStarted> signupResend(@Body ApiModels.SignupRequest body, @Query("channel") String channel);

    @POST("auth/signup/verify")
    Call<ApiModels.Session> signupVerify(@Body ApiModels.SignupVerifyRequest body);

    @POST("auth/login/start")
    Call<ApiModels.CodeSent> loginStart(@Body ApiModels.LoginRequest body);

    @POST("auth/login/verify")
    Call<ApiModels.Session> loginVerify(@Body ApiModels.LoginVerifyRequest body);

    /** Takes the token explicitly: the session is cleared on the phone before this request goes out. */
    @POST("auth/logout")
    Call<ApiModels.Status> logout(@Header("Authorization") String bearer);

    @GET("me")
    Call<ApiModels.Me> me();

    @POST("me/plan")
    Call<ApiModels.PlanResult> choosePlan(@Body ApiModels.PlanRequest body);

    @POST("me/delete/start")
    Call<ApiModels.CodeSent> deleteStart();

    @POST("me/delete")
    Call<ApiModels.Status> deleteAccount(@Body ApiModels.CodeRequest body);

    // ---------------------------------------------------------------- payments

    @POST("pay/init")
    Call<ApiModels.PayInit> payInit(@Body ApiModels.PlanRequest body);

    @GET("pay/status/{tran_id}")
    Call<ApiModels.PaymentStatus> payStatus(@Path("tran_id") String tranId);
}
