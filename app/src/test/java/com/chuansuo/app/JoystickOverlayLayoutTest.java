package com.chuansuo.app;

import android.app.Application;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;

import com.chuansuo.joystick.JoyStick;
import com.chuansuo.joystick.RockerView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class JoystickOverlayLayoutTest {
    @Test
    public void plainInflaterLoadsCompactBubbleAndToolbarIcons() {
        ContextThemeWrapper context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme);
        LayoutInflater inflater = LayoutInflater.from(context);
        ImageButton bubble = (ImageButton) inflater.inflate(R.layout.joystick_bubble, new FrameLayout(context), false);
        int expectedSize = Math.round(48 * context.getResources().getDisplayMetrics().density);
        assertEquals(expectedSize, bubble.getLayoutParams().width);
        assertEquals(expectedSize, bubble.getLayoutParams().height);
        assertEquals(View.VISIBLE, bubble.getVisibility());
        assertNotNull(bubble.getDrawable());

        View panel = inflater.inflate(R.layout.joystick, null);
        assertVisibleIcon(panel, R.id.joystick_history);
        assertVisibleIcon(panel, R.id.joystick_position);
        assertVisibleIcon(panel, R.id.joystick_collapse);
    }

    @Test
    public void joystickCanStartWithoutCreatingABaiduMap() {
        ContextThemeWrapper context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme);
        JoyStick joystick = new JoyStick(context);
        joystick.setCurrentPosition(116.397, 39.908, 27);
        joystick.stopMovement();
        joystick.destroy();
    }

    @Test
    public void rockerReportsHalfTravelAndCancelsLockedMotionOnInterruptedGesture() {
        ContextThemeWrapper context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme);
        RockerView rocker = new RockerView(context);
        int size = View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY);
        rocker.measure(size, size);
        rocker.layout(0, 0, 200, 200);
        List<Double> fractions = new ArrayList<>();
        rocker.setListener((continuous, angle, fraction) -> fractions.add(fraction));

        sendTouch(rocker, MotionEvent.ACTION_DOWN, 100, 100);
        sendTouch(rocker, MotionEvent.ACTION_MOVE, 130, 100);
        sendTouch(rocker, MotionEvent.ACTION_UP, 130, 100);
        assertEquals(1, fractions.size());
        assertEquals(0.5, fractions.get(0), 0);

        sendTouch(rocker, MotionEvent.ACTION_DOWN, 130, 100);
        sendTouch(rocker, MotionEvent.ACTION_CANCEL, 130, 100);
        assertEquals(2, fractions.size());
        assertEquals(0, fractions.get(1), 0);
    }

    private static void sendTouch(RockerView rocker, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
        try {
            rocker.onTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private static void assertVisibleIcon(View panel, int id) {
        ImageButton button = panel.findViewById(id);
        assertEquals(View.VISIBLE, button.getVisibility());
        assertNotNull(button.getDrawable());
    }
}
