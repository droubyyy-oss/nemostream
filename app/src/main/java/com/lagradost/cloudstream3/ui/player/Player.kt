package com.lagradost.cloudstream3.ui.player

import androidx.fragment.app.Fragment

/*
 * See CloudStreamApp.kt. CloudStream's own player, which this app does not have. Some extensions ask of
 * every screen "is this the player?" and closed the app when the class was missing; now the answer is no.
 */
interface IPlayer

abstract class AbstractPlayerFragment : Fragment() {
    open var player: IPlayer? = null
    open fun hasNextMirror(): Boolean = false
    open fun nextMirror() {}
}

class GeneratorPlayer : AbstractPlayerFragment()

enum class CSPlayerEvent(val value: Int) {
    Pause(0), Play(1), SeekForward(2), SeekBack(3), SkipCurrentChapter(4), NextEpisode(5), PrevEpisode(6),
    PlayPauseToggle(7), ToggleMute(8), Restart(9), PlayAsAudio(10)
}

enum class PlayerEventSource { UI, Player, Sync }

enum class SubtitleOrigin { URL, DOWNLOADED_FILE, EMBEDDED_IN_VIDEO }
