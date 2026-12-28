package com.iamkinghabib.androfall;

import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile: one tap in the shade starts Androfall listening,
 * another tap stops it. Starting needs the overlay permission; without
 * it the tile opens the app so setup can finish there.
 */
public class AndrofallTileService extends TileService {

    @Override
    public void onStartListening() {
        refresh();
    }

    @Override
    public void onClick() {
        if (OverlayService.running) {
            OverlayService.stopFromTile(this);
        } else if (Settings.canDrawOverlays(this)) {
            OverlayService.start(this, OverlayService.ACTION_START);
        } else {
            android.content.Intent i = new android.content.Intent(
                    this, MainActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivityAndCollapse(i);
        }
        refresh();
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(OverlayService.running
                ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel("Androfall");
        tile.updateTile();
    }
}
