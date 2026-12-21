package com.chuansuo.root;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Binder;
import android.os.Bundle;

import androidx.core.location.LocationCompat;

/** 通过系统定位服务与内置模块握手；不把 su 授权等同于模块已生效。 */
public final class RootMockLocationClient {
    public enum Status { INACTIVE, ACTIVE, UNAVAILABLE, ERROR, DISABLE_FAILED }

    interface Controller {
        Status setEnabled(boolean enabled);
    }

    interface Transport {
        void send(Bundle request);
    }

    private final Binder lifetime = new Binder();
    private final Transport transport;
    private boolean mayBeEnabled;

    public RootMockLocationClient(Context context) {
        LocationManager locations = context.getApplicationContext().getSystemService(LocationManager.class);
        transport = request -> locations.sendExtraCommand(
                MockLocationProtocol.PROVIDER, MockLocationProtocol.COMMAND, request);
    }

    RootMockLocationClient(Transport transport) {
        this.transport = transport;
    }

    public Status setEnabled(boolean enabled) {
        if (!enabled) {
            if (!mayBeEnabled) return Status.INACTIVE;
            Status disabled = exchange(false);
            if (disabled != Status.INACTIVE) return Status.DISABLE_FAILED;
            mayBeEnabled = false;
            return Status.INACTIVE;
        }
        if (!mayBeEnabled) {
            // 先验证控制端点，模块未安装时不发送启用请求，也不会阻断普通模式。
            Status prepared = exchange(false);
            if (prepared != Status.INACTIVE) return prepared;
        }
        // Binder 返回失败不代表系统端未执行；只能凭明确的关闭回执撤销这个状态。
        mayBeEnabled = true;
        return exchange(true);
    }

    private Status exchange(boolean enabled) {
        Bundle request = new Bundle();
        request.putInt(MockLocationProtocol.REQUEST_VERSION, MockLocationProtocol.VERSION);
        request.putBoolean(MockLocationProtocol.ENABLED, enabled);
        request.putBinder(MockLocationProtocol.TOKEN, lifetime);
        try {
            transport.send(request);
            int version = request.getInt(MockLocationProtocol.RESPONSE_VERSION, 0);
            if (version == 0) return Status.UNAVAILABLE;
            if (version != MockLocationProtocol.VERSION
                    || request.getBoolean(MockLocationProtocol.ENABLED) != enabled) return Status.ERROR;
            Location probe = request.getParcelable(MockLocationProtocol.PROBE);
            if (probe == null || !MockLocationProtocol.PROBE_PROVIDER.equals(probe.getProvider())
                    || LocationCompat.isMock(probe) == enabled) return Status.ERROR;
            return enabled ? Status.ACTIVE : Status.INACTIVE;
        } catch (RuntimeException failure) {
            return Status.ERROR;
        }
    }
}
