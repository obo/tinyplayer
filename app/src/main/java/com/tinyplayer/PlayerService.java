package com.tinyplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.List;

/** Plays the playlist in a foreground service, so that the music goes on with the screen off. */
public class PlayerService extends Service implements MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener,
        AudioManager.OnAudioFocusChangeListener {
    static final String CHANNEL = "tinyplayer";
    static final int NOTIF_ID = 1;
    static final String A_TOGGLE = "tp.toggle", A_NEXT = "tp.next", A_PREV = "tp.prev", A_STOP = "tp.stop";

    final List<Uri> uris = new ArrayList<>();
    final List<String> names = new ArrayList<>();
    int index = -1;
    MediaPlayer mp;
    boolean prepared, wantPlay, foreground, pausedByFocus;
    String error;
    AudioManager am;
    AudioFocusRequest focusReq;
    MediaSession session;     // makes the Bluetooth / headset buttons reach this player

    public class LocalBinder extends Binder {
        PlayerService get() { return PlayerService.this; }
    }
    final IBinder binder = new LocalBinder();

    final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { pause(); }
    };

    @Override public void onCreate() {
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        session = new MediaSession(this, "TinyPlayer");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onStop() { pause(); }
            @Override public void onSeekTo(long pos) { seekTo((int) pos); }
        });
        session.setActive(true);
        updateSession();
    }

    /** keeps the media session (and thereby the headset buttons) in step with the player; also while paused */
    void updateSession() {
        if (session == null) return;
        int st = isPlaying() ? PlaybackState.STATE_PLAYING
                : (wantPlay && !prepared && index >= 0) ? PlaybackState.STATE_BUFFERING
                : index >= 0 ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_STOPPED;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SEEK_TO;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
                .setState(st, position(), st == PlaybackState.STATE_PLAYING ? 1f : 0f).build());
        if (index >= 0 && index < names.size())
            session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, names.get(index))
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration()).build());
        if (!session.isActive()) session.setActive(true);
    }

    @Override public IBinder onBind(Intent i) { return binder; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String a = i == null ? null : i.getAction();
        if (!foreground) startFg();           // started with startForegroundService: must call startForeground quickly
        if (A_TOGGLE.equals(a)) toggle();
        else if (A_NEXT.equals(a)) next();
        else if (A_PREV.equals(a)) prev();
        else if (A_STOP.equals(a)) { stopAll(); }
        return START_NOT_STICKY;
    }

    // ---- control used by the activity
    void setPlaylist(List<Uri> u, List<String> n, int start) {
        uris.clear(); uris.addAll(u); names.clear(); names.addAll(n);
        if (!uris.isEmpty()) play(Math.max(0, Math.min(start, uris.size() - 1)));
    }

    void play(int i) {
        index = i; error = null; prepared = false; wantPlay = true; pausedByFocus = false;
        releasePlayer();
        if (!requestFocus()) { wantPlay = false; }
        mp = new MediaPlayer();
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setAudioAttributes(new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setUsage(AudioAttributes.USAGE_MEDIA).build());
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        mp.setOnPreparedListener(p -> { prepared = true; if (wantPlay) p.start(); notifyState(); });
        try {
            mp.setDataSource(this, uris.get(i));
            mp.prepareAsync();
        } catch (Exception e) {
            error = names.get(i) + ": " + e.getClass().getSimpleName();
            skipBad();
        }
        notifyState();
    }

    void skipBad() { if (index + 1 < uris.size()) play(index + 1); else { wantPlay = false; notifyState(); } }

    void toggle() { if (isPlaying()) pause(); else resume(); }
    void pause() { wantPlay = false; if (mp != null && prepared && mp.isPlaying()) mp.pause(); notifyState(); }
    void resume() {
        if (mp == null || !prepared) { if (index >= 0) play(index); return; }
        wantPlay = true; requestFocus(); mp.start(); notifyState();
    }
    void next() { if (index + 1 < uris.size()) play(index + 1); }
    void prev() {
        if (mp != null && prepared && mp.getCurrentPosition() > 3000) { mp.seekTo(0); return; }
        if (index > 0) play(index - 1);
    }
    void seekTo(int ms) { if (mp != null && prepared) mp.seekTo(ms); }
    boolean isPlaying() { return mp != null && prepared && mp.isPlaying(); }
    int position() { return mp != null && prepared ? mp.getCurrentPosition() : 0; }
    int duration() { return mp != null && prepared ? mp.getDuration() : 0; }

    void stopAll() {
        wantPlay = false; releasePlayer(); abandonFocus();
        stopForeground(true); foreground = false; stopSelf();
    }

    void releasePlayer() {
        if (mp != null) { try { mp.release(); } catch (Exception ignored) { } mp = null; }
        prepared = false;
    }

    // ---- callbacks
    @Override public void onCompletion(MediaPlayer p) {
        if (index + 1 < uris.size()) play(index + 1);
        else { wantPlay = false; prepared = false; notifyState(); }       // playlist finished
    }

    @Override public boolean onError(MediaPlayer p, int what, int extra) {
        error = (index >= 0 && index < names.size() ? names.get(index) : "?") + ": error " + what + "/" + extra;
        skipBad();
        return true;
    }

    @Override public void onAudioFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT || change == AudioManager.AUDIOFOCUS_LOSS) {
            if (isPlaying()) { pausedByFocus = change != AudioManager.AUDIOFOCUS_LOSS; pause(); }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN && pausedByFocus) { pausedByFocus = false; resume(); }
    }

    boolean requestFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusReq == null)
                focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setOnAudioFocusChangeListener(this)
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build();
            return am.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
        return am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    void abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) { if (focusReq != null) am.abandonAudioFocusRequest(focusReq); }
        else am.abandonAudioFocus(this);
    }

    // ---- notification
    PendingIntent act(String a, int code) {
        Intent i = new Intent(this, PlayerService.class).setAction(a);
        int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(this, code, i, f) : PendingIntent.getService(this, code, i, f);
    }

    Notification build() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        String title = index >= 0 && index < names.size() ? names.get(index) : "TinyPlayer";
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        b.setSmallIcon(android.R.drawable.ic_media_play).setContentTitle(title)
                .setContentText(error != null ? error : (index >= 0 ? (index + 1) + " / " + uris.size() : ""))
                .setContentIntent(open).setOngoing(isPlaying()).setOnlyAlertOnce(true).setShowWhen(false);
        b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        b.addAction(android.R.drawable.ic_media_previous, "Prev", act(A_PREV, 1));
        b.addAction(isPlaying() ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, isPlaying() ? "Pause" : "Play", act(A_TOGGLE, 2));
        b.addAction(android.R.drawable.ic_media_next, "Next", act(A_NEXT, 3));
        b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", act(A_STOP, 4));
        return b.build();
    }

    void startFg() {
        Notification n = build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NOTIF_ID, n);
        foreground = true;
    }

    void notifyState() {
        updateSession();
        if (foreground) ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, build());
    }

    @Override public void onDestroy() {
        try { unregisterReceiver(noisy); } catch (Exception ignored) { }
        releasePlayer(); abandonFocus();
        if (session != null) { session.setActive(false); session.release(); session = null; }
    }
}
