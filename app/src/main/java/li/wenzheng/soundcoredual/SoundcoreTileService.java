package li.wenzheng.soundcoredual;

import android.app.PendingIntent;
import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Unhighlighted Quick Settings tile that opens the Soundcore Dual switcher card.
 */
public class SoundcoreTileService extends TileService {
    private void refreshTileState() {
        Tile tile = getQsTile();
        if (tile != null) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle("Dual Devices");
            tile.updateTile();
        }
    }

    @Override
    public void onTileAdded() {
        refreshTileState();
    }

    @Override
    public void onStartListening() {
        refreshTileState();
    }

    @Override
    public void onClick() {
        refreshTileState();
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        startActivityAndCollapse(pi);
    }
}
