package com.fongmi.android.tv.db.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.fongmi.android.tv.bean.MediaMetadataCache;

import java.util.List;

@Dao
public interface MediaMetadataDao {

    @Query("SELECT * FROM MediaMetadataCache WHERE cacheKey = :key LIMIT 1")
    MediaMetadataCache find(String key);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(MediaMetadataCache item);

    @Query("DELETE FROM MediaMetadataCache WHERE cacheKey = :key")
    void delete(String key);

    @Query("DELETE FROM MediaMetadataCache WHERE cacheKey LIKE :pattern ESCAPE '\\'")
    int deleteByPrefix(String pattern);

    @Query("DELETE FROM MediaMetadataCache WHERE expiresAt <= :now")
    int deleteExpired(long now);

    @Query("DELETE FROM MediaMetadataCache")
    void deleteAll();

    @Query("SELECT * FROM MediaMetadataCache")
    List<MediaMetadataCache> findAll();

    @Query("SELECT COUNT(*) FROM MediaMetadataCache")
    int count();
}
