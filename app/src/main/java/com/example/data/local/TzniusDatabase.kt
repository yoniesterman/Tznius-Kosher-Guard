package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.ContentCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        CategoryPolicyEntity::class,
        DomainRuleEntity::class,
        AppPolicyEntity::class,
        ActivityLogEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class TzniusDatabase : RoomDatabase() {
    abstract fun categoryPolicyDao(): CategoryPolicyDao
    abstract fun domainRuleDao(): DomainRuleDao
    abstract fun appPolicyDao(): AppPolicyDao
    abstract fun activityLogDao(): ActivityLogDao

    companion object {
        @Volatile
        private var INSTANCE: TzniusDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_policies ADD COLUMN waBlockMetaAi INTEGER NOT NULL DEFAULT 1")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_policies ADD COLUMN imageEngineOverride TEXT DEFAULT NULL")
            }
        }

        fun getInstance(context: Context): TzniusDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(appContext: Context): TzniusDatabase {
            lateinit var db: TzniusDatabase
            db = Room.databaseBuilder(
                appContext,
                TzniusDatabase::class.java,
                "tznius_guard.db"
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .fallbackToDestructiveMigration(true)
                .addCallback(object : Callback() {
                    override fun onCreate(database: SupportSQLiteDatabase) {
                        super.onCreate(database)
                        CoroutineScope(Dispatchers.IO).launch {
                            seedDefaultCategories(db)
                        }
                    }
                })
                .build()
            return db
        }

        suspend fun seedDefaultCategories(db: TzniusDatabase) {
            val existingIds = db.categoryPolicyDao().getAllSnapshot()
                .map { it.categoryId }
                .toSet()
            val missing = ContentCategory.entries
                .filter { it.id !in existingIds }
                .map { category ->
                    CategoryPolicyEntity(
                        categoryId = category.id,
                        enabled = category.defaultEnabled
                    )
                }
            if (missing.isNotEmpty()) {
                db.categoryPolicyDao().upsertAll(missing)
            }
        }
    }
}
