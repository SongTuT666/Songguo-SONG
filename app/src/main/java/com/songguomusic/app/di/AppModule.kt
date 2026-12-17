package com.songguomusic.app.di

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import com.songguomusic.app.data.db.AppDatabase
import com.songguomusic.app.data.db.FavoriteDao
import com.songguomusic.app.data.db.PlaylistDao
import com.songguomusic.app.data.db.RecentDao
import com.songguomusic.app.data.listening.ListeningLegacySource
import com.songguomusic.app.data.listening.DataStoreListeningLegacySource
import com.songguomusic.app.data.remote.LrclibApi
import com.songguomusic.app.data.remote.MusicSourceApi
import com.songguomusic.app.data.remote.OkHttpLrclibApi
import com.songguomusic.app.data.remote.OkHttpMusicSourceApi
import com.songguomusic.app.player.SpectrumProcessor
import com.songguomusic.app.network.SongHttpClients
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

@UnstableApi
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(clients: SongHttpClients): OkHttpClient = clients.api

    @Provides
    @Singleton
    fun provideMusicSourceApi(clients: SongHttpClients, json: Json): MusicSourceApi =
        OkHttpMusicSourceApi(clients.api, json)

    @Provides
    @Singleton
    fun provideLrclibApi(json: Json, clients: SongHttpClients): LrclibApi =
        OkHttpLrclibApi(clients.lyrics, json)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.FILE_NAME)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5)
            .build()

    @Provides
    fun provideFavoriteDao(database: AppDatabase): FavoriteDao = database.favoriteDao()

    @Provides
    fun providePlaylistDao(database: AppDatabase): PlaylistDao = database.playlistDao()

    @Provides
    fun provideRecentDao(database: AppDatabase): RecentDao = database.recentDao()

    @Provides
    fun provideListeningLegacySource(source: DataStoreListeningLegacySource): ListeningLegacySource = source

    @Provides
    @Singleton
    fun provideSpectrumProcessor(): SpectrumProcessor = SpectrumProcessor()
}
