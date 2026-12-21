package com.chuansuo.root.hook;

import android.location.Location;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import androidx.annotation.RequiresApi;

import java.util.HashMap;
import java.util.Map;

/** 系统进程内的短期会话。仅分发副本去标记，系统缓存保留 mock 位用于正常清理。 */
@RequiresApi(Build.VERSION_CODES.S)
final class MockLocationSessions {
    private static final String SOURCE = "com.chuansuo.root.internal_source";
    private static final String UID = "uid";
    private static final String GENERATION = "generation";
    private final Map<Integer, Session> sessions = new HashMap<>();
    private long generation;

    synchronized boolean setEnabled(int uid, IBinder token, boolean enabled) {
        Session previous = sessions.get(uid);
        if (!enabled) {
            remove(uid, previous);
            return false;
        }
        if (token == null || !token.isBinderAlive()) {
            remove(uid, previous);
            return false;
        }
        if (previous != null && previous.token.equals(token)) return true;
        Session next = new Session(uid, token, ++generation);
        try {
            token.linkToDeath(next, 0);
        } catch (RemoteException | RuntimeException unavailable) {
            remove(uid, previous);
            return false;
        }
        remove(uid, previous);
        sessions.put(uid, next);
        // 死亡可能与 linkToDeath 并发，不能把已死亡的会话重新加入映射。
        if (!token.isBinderAlive()) remove(uid, next);
        return sessions.get(uid) == next;
    }

    /** 只能从经过系统 Binder 接口核验的调用 UID 建立来源，忽略提交者自带的 tag。 */
    synchronized Location submitted(int uid, Location original) {
        Bundle extras = original.getExtras();
        Session session = sessions.get(uid);
        boolean marked = extras != null && extras.containsKey(SOURCE);
        if (session == null && !marked) return original;
        Location copy = new Location(original);
        Bundle updated = extras == null ? new Bundle() : new Bundle(extras);
        updated.remove(SOURCE);
        if (session != null && session.token.isBinderAlive()) {
            Bundle source = new Bundle();
            source.putInt(UID, uid);
            source.putLong(GENERATION, session.generation);
            updated.putBundle(SOURCE, source);
        }
        copy.setExtras(updated.isEmpty() ? null : updated);
        return copy;
    }

    /** LocationFudger 会删掉 extras；只转移内部来源，绝不恢复精确位置附带的数据。 */
    synchronized Location coarse(Location fine, Location coarse) {
        Bundle source = source(fine);
        if (!matches(source)) return coarse;
        Location copy = new Location(coarse);
        Bundle extras = coarse.getExtras() == null ? new Bundle() : new Bundle(coarse.getExtras());
        extras.putBundle(SOURCE, new Bundle(source));
        copy.setExtras(extras);
        return copy;
    }

    /** 返回 null 表示不需要改写；带内部来源时始终剥离 tag，禁止跨进程泄漏。 */
    synchronized Location outgoing(Location original) {
        Bundle extras = original.getExtras();
        if (extras == null || !extras.containsKey(SOURCE)) return null;
        boolean hide = original.isMock() && matches(source(original));
        Location copy = new Location(original);
        Bundle updated = new Bundle(extras);
        updated.remove(SOURCE);
        copy.setExtras(updated.isEmpty() ? null : updated);
        if (hide) copy.setMock(false);
        return copy;
    }

    private static Bundle source(Location location) {
        Bundle extras = location.getExtras();
        if (extras == null) return null;
        Object source = extras.get(SOURCE);
        return source instanceof Bundle ? (Bundle) source : null;
    }

    private boolean matches(Bundle source) {
        if (source == null) return false;
        Session session = sessions.get(source.getInt(UID, -1));
        return session != null && session.generation == source.getLong(GENERATION, -1)
                && session.token.isBinderAlive();
    }

    private void remove(int uid, Session expected) {
        if (expected == null || sessions.get(uid) != expected) return;
        sessions.remove(uid);
        try {
            expected.token.unlinkToDeath(expected, 0);
        } catch (RuntimeException ignored) {
            // 进程已退出时，死亡监听可能已由 Binder 清除。
        }
    }

    private final class Session implements IBinder.DeathRecipient {
        final int uid;
        final IBinder token;
        final long generation;

        Session(int uid, IBinder token, long generation) {
            this.uid = uid;
            this.token = token;
            this.generation = generation;
        }

        @Override public void binderDied() {
            synchronized (MockLocationSessions.this) {
                remove(uid, this);
            }
        }
    }
}
