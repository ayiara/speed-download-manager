package com.sdm.speeddownloadmanager.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DomainRuleDao {

    @Query("SELECT * FROM domain_rules ORDER BY hostPattern ASC")
    fun observeAllRules(): Flow<List<DomainRuleEntity>>

    @Query("SELECT * FROM domain_rules ORDER BY hostPattern ASC")
    suspend fun getAllRules(): List<DomainRuleEntity>

    @Query("SELECT * FROM domain_rules WHERE enabled = 1 ORDER BY hostPattern ASC")
    suspend fun getEnabledRules(): List<DomainRuleEntity>

    @Query("SELECT * FROM domain_rules WHERE hostPattern = :hostPattern LIMIT 1")
    suspend fun getRuleByPattern(hostPattern: String): DomainRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(rule: DomainRuleEntity): Long

    @Query("UPDATE domain_rules SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setRuleEnabled(
        id: Long,
        enabled: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM domain_rules WHERE id = :id")
    suspend fun deleteRuleById(id: Long)

    @Query("DELETE FROM domain_rules")
    suspend fun deleteAllRules()
}
