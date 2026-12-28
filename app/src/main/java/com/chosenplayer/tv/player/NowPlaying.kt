package com.chosenplayer.tv.player

import com.chosenplayer.tv.model.ChannelItem
import com.chosenplayer.tv.model.EpgProgram
import com.chosenplayer.tv.model.EpisodeItem
import com.chosenplayer.tv.model.RecordingFileItem
import com.chosenplayer.tv.model.SeriesItem
import com.chosenplayer.tv.model.VodItem

/** What is really playing. Not the same as the item that is highlighted in a list. */
sealed class NowPlaying {
    abstract val serverId: String
    abstract val title: String
    abstract val subtitle: String
    abstract val errorLabel: String
    open val isLive: Boolean get() = false

    data class Live(val channel: ChannelItem, override val subtitle: String) : NowPlaying() {
        override val serverId get() = channel.serverId
        override val title get() = channel.name
        override val errorLabel get() = "Play error"
        override val isLive get() = true
    }

    data class Radio(val station: ChannelItem) : NowPlaying() {
        override val serverId get() = station.serverId
        override val title get() = station.name
        override val subtitle get() = station.categoryName
        override val errorLabel get() = "Radio error"
        override val isLive get() = true
    }

    /** [skippedMs] is how far inside the program the link itself begins. */
    data class Catchup(val channel: ChannelItem, val program: EpgProgram, val skippedMs: Long = 0L) : NowPlaying() {
        override val serverId get() = channel.serverId
        override val title get() = "${channel.name} · ↺"
        override val subtitle get() = program.title
        override val errorLabel get() = "Catchup error"
    }

    data class Movie(val item: VodItem) : NowPlaying() {
        override val serverId get() = item.serverId
        override val title get() = item.name
        override val subtitle get() = item.categoryName
        override val errorLabel get() = "VOD error"
    }

    data class Episode(val series: SeriesItem, val episode: EpisodeItem) : NowPlaying() {
        override val serverId get() = episode.serverId
        override val title get() = "${series.name} · S%02dE%02d".format(episode.seasonNumber, episode.episodeNumber)
        override val subtitle get() = episode.title
        override val errorLabel get() = "Episode error"
    }

    data class Recording(val item: RecordingFileItem) : NowPlaying() {
        override val serverId get() = ""
        override val title get() = item.channelName
        override val subtitle get() = item.fileName
        override val errorLabel get() = "Play error"
    }
}
