package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryPolicyDao {
    @Query("SELECT * FROM category_policies ORDER BY categoryId ASC")
    fun observeAll(): Flow<List<CategoryPolicyEntity>>

    @Query("SELECT * FROM category_policies")
    suspend fun getAllSnapshot(): List<CategoryPolicyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CategoryPolicyEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CategoryPolicyEntity>)

    @Query("DELETE FROM category_policies")
    suspend fun clearAll()
}

@Dao
interface DomainRuleDao {
    @Query("SELECT * FROM domain_rules ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DomainRuleEntity>>

    @Query("SELECT * FROM domain_rules ORDER BY createdAt DESC")
    suspend fun getAllSnapshot(): List<DomainRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: DomainRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<DomainRuleEntity>)

    @Query("DELETE FROM domain_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM domain_rules")
    suspend fun clearAll()
}

@Dao
interface AppPolicyDao {
    @Query("SELECT * FROM app_policies ORDER BY appLabel ASC")
    fun observeAll(): Flow<List<AppPolicyEntity>>

    @Query("SELECT * FROM app_policies")
    suspend fun getAllSnapshot(): List<AppPolicyEntity>

    @Query("SELECT * FROM app_policies WHERE packageName = :packageName LIMIT 1")
    suspend fun getByPackage(packageName: String): AppPolicyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AppPolicyEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<AppPolicyEntity>)

    @Query("DELETE FROM app_policies")
    suspend fun clearAll()
}

@Dao
interface ActivityLogDao {
    @Query("SELECT * FROM activity_logs ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int = 500): Flow<List<ActivityLogEntity>>

    @Query("SELECT * FROM activity_logs WHERE timestamp >= :sinceMillis ORDER BY timestamp DESC")
    fun observeSince(sinceMillis: Long): Flow<List<ActivityLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: ActivityLogEntity)

    @Query("DELETE FROM activity_logs WHERE timestamp < :cutoffMillis")
    suspend fun pruneOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM activity_logs")
    suspend fun clearAll()

    @Query("SELECT COALESCE(SUM(triggerCount), 0) FROM activity_logs WHERE eventType = :eventType AND timestamp >= :sinceMillis")
    fun observeSumByTypeSince(eventType: String, sinceMillis: Long): Flow<Int>
}
