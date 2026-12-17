package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "category_policies")
data class CategoryPolicyEntity(
    @PrimaryKey val categoryId: String,
    val enabled: Boolean,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "domain_rules",
    indices = [Index(value = ["pattern"], unique = true)]
)
data class DomainRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val matchType: String, // EXACT, WILDCARD, KEYWORD
    val action: String,    // BLOCK, ALLOW
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "app_policies")
data class AppPolicyEntity(
    @PrimaryKey val packageName: String,
    val appLabel: String,
    val policyMode: String, // FILTERED, TRUSTED_BYPASS, BLOCKED
    val imageEngineOverride: String? = null, // null = Global Default, or ImageFilterEngineMode.name
    val waBlockChannels: Boolean = true,
    val waBlockStatus: Boolean = true,
    val waBlockMetaAi: Boolean = true,
    val waMaskProfilePhotos: Boolean = true,
    val ytBlockShorts: Boolean = true,
    val ytBlockHomeFeed: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "activity_logs",
    indices = [Index(value = ["timestamp"]), Index(value = ["eventType"])]
)
data class ActivityLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val eventType: String, // DNS_BLOCKED, SHORT_FORM_VIDEO, SKIN_MASKED, APP_GUARD
    val target: String,
    val categoryOrSource: String,
    val details: String,
    val triggerCount: Int = 1
)
