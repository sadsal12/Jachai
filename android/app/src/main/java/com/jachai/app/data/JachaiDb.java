package com.jachai.app.data;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

/**
 * On-phone history. Every schema change bumps the version and adds a Migration to MIGRATIONS (schemas are exported
 * to app/schemas/): never fallbackToDestructiveMigration, or an app update would wipe people's history.
 */
@Database(entities = {CheckEntity.class}, version = 1, exportSchema = true)
public abstract class JachaiDb extends RoomDatabase {
    private static volatile JachaiDb instance;

    public abstract CheckDao checks();

    static final androidx.room.migration.Migration[] MIGRATIONS = {};

    public static JachaiDb get(Context context) {
        if (instance == null) {
            synchronized (JachaiDb.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(context.getApplicationContext(), JachaiDb.class, "jachai.db")
                            .addMigrations(MIGRATIONS)
                            .build();
                }
            }
        }
        return instance;
    }
}
