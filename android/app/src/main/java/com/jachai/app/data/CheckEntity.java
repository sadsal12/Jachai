package com.jachai.app.data;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/** One finished check, kept on the phone so it can be reopened offline and counted in Insights. */
@Entity(tableName = "checks", indices = {@Index({"userId", "createdAt"}), @Index({"userId", "jobId"})})
public class CheckEntity {
    public static final String RED = "red", GREEN = "green", UNSURE = "unsure";
    public static final String TEXT = "text", PHOTO = "photo", VIDEO = "video";

    @PrimaryKey(autoGenerate = true) public long id;
    /** The account it belongs to: history is per account, hidden after sign-out, wiped on account deletion. */
    public long userId;
    /** Epoch milliseconds. */
    public long createdAt;
    /** The phone's time zone when the check was made, so travelling doesn't move past checks to other days. */
    @NonNull public String zoneId = "UTC";
    @NonNull public String kind = TEXT;
    @NonNull public String verdict = GREEN;
    public String label;
    public double confidence;
    public String titleEn;
    public String titleBn;
    public String explanationEn;
    public String explanationBn;
    public String engine;
    /** What was checked (the text, or text read from a screenshot), shortened. */
    public String snippet;
    public String matchedClaimEn;
    public String matchedClaimBn;
    public String jobId;

    public boolean isRed() {
        return RED.equals(verdict);
    }
}
