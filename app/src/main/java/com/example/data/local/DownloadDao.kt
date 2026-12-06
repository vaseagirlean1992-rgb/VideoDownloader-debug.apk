package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_tasks WHERE status != 'COMPLETED' ORDER BY createdAt DESC")
    fun observeActiveAndQueuedTasks(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = 'COMPLETED' ORDER BY completedAt DESC, createdAt DESC")
    fun observeCompletedDownloads(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :id")
    suspend fun getTaskById(id: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED', 'EXTRACTING', 'DOWNLOADING', 'MUXING')")
    suspend fun getRunningTasks(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTaskEntity): Long

    @Update
    suspend fun updateTask(task: DownloadTaskEntity)

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteTaskById(id: Long)

    @Query("SELECT * FROM ignore_rules ORDER BY isPredefined DESC, pattern ASC")
    fun observeIgnoreRules(): Flow<List<IgnoreRuleEntity>>

    @Query("SELECT * FROM ignore_rules WHERE isEnabled = 1")
    suspend fun getEnabledIgnoreRules(): List<IgnoreRuleEntity>

    @Query("SELECT COUNT(*) FROM ignore_rules")
    suspend fun countIgnoreRules(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreRules(rules: List<IgnoreRuleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIgnoreRule(rule: IgnoreRuleEntity)

    @Update
    suspend fun updateIgnoreRule(rule: IgnoreRuleEntity)

    @Query("DELETE FROM ignore_rules WHERE id = :id AND isPredefined = 0")
    suspend fun deleteCustomRule(id: Long)
}
