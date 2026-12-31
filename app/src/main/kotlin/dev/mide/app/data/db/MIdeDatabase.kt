package dev.mide.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Database(
    entities = [ProjectEntity::class, ConversationEntity::class, ChatMessageEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class MIdeDatabase : RoomDatabase() {
    abstract fun dao(): MIdeDao
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): MIdeDatabase =
        Room.databaseBuilder(context, MIdeDatabase::class.java, "mide.db").build()

    @Provides
    fun provideDao(db: MIdeDatabase): MIdeDao = db.dao()

    @Provides
    @Singleton
    fun provideContext(@ApplicationContext context: Context): Context = context
}
