package com.jachai.app.api;

import com.google.gson.annotations.SerializedName;

import java.util.List;
import java.util.Map;

/** JSON shapes of the API. See docs/API_CONTRACT.md. Field names must match the server (kept by ProGuard rules). */
public final class ApiModels {
    private ApiModels() {}

    // ---------------------------------------------------------------- checks

    public static class JobCreated {
        @SerializedName("job_id") public String jobId;
        public String status;
        @SerializedName("poll_after_ms") public int pollAfterMs;
    }

    public static class TextRequest {
        public final String text;

        public TextRequest(String text) {
            this.text = text;
        }
    }

    public static class Bilingual {
        public String en;
        public String bn;
    }

    public static class MatchedClaim {
        public String id;
        @SerializedName("claim_en") public String claimEn;
        @SerializedName("claim_bn") public String claimBn;
        public double similarity;
    }

    public static class Result {
        @SerializedName("job_id") public String jobId;
        public String status;
        public String kind;
        public String verdict;
        public String label;
        public Double confidence;
        @SerializedName("fake_probability") public Double fakeProbability;
        public Bilingual title;
        public Bilingual explanation;
        public String engine;
        @SerializedName("frames_analyzed") public Integer framesAnalyzed;
        @SerializedName("matched_claim") public MatchedClaim matchedClaim;
        @SerializedName("extracted_text") public String extractedText;
        @SerializedName("elapsed_ms") public Integer elapsedMs;

        public boolean isFinished() {
            return "done".equals(status) || "error".equals(status);
        }

        public boolean isError() {
            return "error".equals(status) || ("done".equals(status) && verdict == null);
        }

        public boolean isRed() {
            return "red".equals(verdict);
        }
    }

    public static class Health {
        public String status;
        public String version;
        @SerializedName("mock_mode") public boolean mockMode;
    }

    // ---------------------------------------------------------------- account

    public static class User {
        public long id;
        public String name;
        public String phone;
        public String email;
        @SerializedName("phone_verified") public boolean phoneVerified;
        @SerializedName("email_verified") public boolean emailVerified;
        @SerializedName("plan_chosen") public String planChosen;
        @SerializedName("created_at") public double createdAt;
    }

    /** What the account may do right now. Times are Unix seconds from the server. */
    public static class Entitlement {
        public static final String FREE = "free", TRIAL = "trial", PREMIUM = "premium", EXPIRED = "expired";

        public String tier;
        public String plan;
        @SerializedName("expires_at") public Double expiresAt;
        public boolean unlimited;
        @SerializedName("free_limit") public int freeLimit;
        @SerializedName("window_hours") public int windowHours;
        @SerializedName("checks_left") public Integer checksLeft;
        @SerializedName("next_free_at") public Double nextFreeAt;
        @SerializedName("trial_available") public boolean trialAvailable;
        public boolean sandbox;
        @SerializedName("server_time") public double serverTime;
    }

    public static class Me {
        public User user;
        public Entitlement entitlement;
    }

    public static class SignupRequest {
        public final String name, phone, email, country;

        public SignupRequest(String name, String phone, String email, String country) {
            this.name = name;
            this.phone = phone;
            this.email = email;
            this.country = country;
        }
    }

    public static class SignupVerifyRequest {
        public final String name, phone, email, country;
        @SerializedName("sms_code") public final String smsCode;
        @SerializedName("email_code") public final String emailCode;

        public SignupVerifyRequest(SignupRequest r, String smsCode, String emailCode) {
            name = r.name;
            phone = r.phone;
            email = r.email;
            country = r.country;
            this.smsCode = smsCode;
            this.emailCode = emailCode;
        }
    }

    public static class CodeSent {
        public String channel;
        @SerializedName("sent_to") public String sentTo;
        @SerializedName("dev_code") public String devCode;
        @SerializedName("expires_in") public int expiresIn;
        @SerializedName("resend_after") public int resendAfter;
    }

    public static class SignupStarted {
        public String phone;
        public String email;
        public List<String> channels;
        public Map<String, CodeSent> sent;
        @SerializedName("expires_in") public int expiresIn;
        @SerializedName("resend_after") public int resendAfter;
    }

    public static class LoginRequest {
        public final String identifier;
        public final String channel;

        public LoginRequest(String identifier, String channel) {
            this.identifier = identifier;
            this.channel = channel;
        }
    }

    public static class LoginVerifyRequest {
        public final String identifier, code;

        public LoginVerifyRequest(String identifier, String code) {
            this.identifier = identifier;
            this.code = code;
        }
    }

    public static class Session {
        public String token;
        public User user;
    }

    public static class CodeRequest {
        public final String code;

        public CodeRequest(String code) {
            this.code = code;
        }
    }

    public static class PlanRequest {
        public final String plan;

        public PlanRequest(String plan) {
            this.plan = plan;
        }
    }

    public static class PlanResult {
        public Entitlement entitlement;
    }

    // ---------------------------------------------------------------- payments

    public static class PayInit {
        @SerializedName("tran_id") public String tranId;
        @SerializedName("gateway_url") public String gatewayUrl;
        public double amount;
        public String currency;
        public boolean sandbox;
    }

    public static class Payment {
        @SerializedName("tran_id") public String tranId;
        public String plan;
        public String status;
    }

    public static class PaymentStatus {
        public Payment payment;
        public Entitlement entitlement;
    }

    public static class Status {
        public String status;
    }
}
