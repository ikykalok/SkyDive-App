package com.ikykalok.skydive.platform.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.agent.HudPhase
import com.ikykalok.skydive.platform.overlay.TopHudOverlayService

/**
 * Android Quick Settings Tile: tap from anywhere to start/stop SkyDive listening.
 */
class SkyDiveTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val app = SkyDiveApplication.maybeInstance() ?: return
        val phase = app.agentController.uiState.value.phase
        if (phase == HudPhase.LISTENING || phase == HudPhase.ACTING || phase == HudPhase.THINKING) {
            app.agentController.stopActiveRun()
        } else {
            TopHudOverlayService.start(this)
            app.agentController.startVoiceListening()
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val active = SkyDiveApplication.maybeInstance()?.agentController?.uiState?.value?.isRunning == true
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (active) "Stop SkyDive" else "SkyDive"
        tile.updateTile()
    }
}
