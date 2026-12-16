package com.jachai.app.data;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

import java.util.List;

@Dao
public interface CheckDao {
    @Insert
    long insert(CheckEntity check);

    @Query("SELECT * FROM checks WHERE id = :id AND userId = :userId")
    CheckEntity byId(long userId, long id);

    @Query("SELECT COUNT(*) FROM checks WHERE userId = :userId AND jobId = :jobId")
    int countJob(long userId, String jobId);

    @Query("SELECT * FROM checks WHERE userId = :userId ORDER BY createdAt DESC LIMIT :limit")
    List<CheckEntity> recent(long userId, int limit);

    @Query("SELECT * FROM checks WHERE userId = :userId ORDER BY createdAt")
    List<CheckEntity> all(long userId);

    @Query("SELECT * FROM checks WHERE userId = :userId AND createdAt >= :since ORDER BY createdAt")
    List<CheckEntity> since(long userId, long since);

    @Query("DELETE FROM checks WHERE userId = :userId")
    void deleteForUser(long userId);
}
