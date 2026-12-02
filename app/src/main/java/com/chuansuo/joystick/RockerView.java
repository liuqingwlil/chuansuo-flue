package com.chuansuo.joystick;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.VectorDrawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.chuansuo.app.R;

public class RockerView extends View {
    private Paint outerCirclePaint;
    private Paint innerCirclePaint;
    private Paint padBorderPaint;
    private final Drawable[] directionHints = new Drawable[4];
    private Paint innerIconPaint;
    /** 内圆中心x坐标 */
    private float innerCenterX;
    /** 内圆中心y坐标 */
    private float innerCenterY;
    /** view中心点x坐标 */
    private float viewCenterX;
    /** view中心点y左边 */
    private float viewCenterY;
    /** 外圆半径 */
    private int outerCircleRadius;
    /** 内圆半径 */
    private int innerCircleRadius;

    private Bitmap mRockerBitmap = null;
    private boolean isAuto = false;
    private boolean isClick = false;
    private int activePointerId = -1;

    private RockerViewClickListener mListener;
    private final Context mContext;

    private Rect srcRect = null;
    private Rect dstRect = null;

    public RockerView(Context context) {
        super(context);
        mContext = context;
        init();
    }

    public RockerView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        mContext = context;
        init();
    }

    private void init() {
        outerCirclePaint = new Paint();
        outerCirclePaint.setColor(ContextCompat.getColor(mContext, R.color.ui_canvas));
        outerCirclePaint.setAntiAlias(true);

        innerCirclePaint = new Paint();
        innerCirclePaint.setColor(ContextCompat.getColor(mContext, R.color.colorPrimary));
        innerCirclePaint.setAntiAlias(true);

        padBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        padBorderPaint.setStyle(Paint.Style.STROKE);
        padBorderPaint.setStrokeWidth(getResources().getDisplayMetrics().density);
        padBorderPaint.setColor(ContextCompat.getColor(mContext, R.color.ui_line));
        int[] directionIcons = {R.drawable.ic_up, R.drawable.ic_right, R.drawable.ic_down, R.drawable.ic_left};
        for (int index = 0; index < directionHints.length; index++) {
            Drawable icon = ContextCompat.getDrawable(mContext, directionIcons[index]);
            if (icon != null) {
                icon = icon.mutate();
                icon.setTint(ContextCompat.getColor(mContext, R.color.ui_ink));
            }
            directionHints[index] = icon;
        }

        innerIconPaint = new Paint();
        innerIconPaint.setColorFilter(new PorterDuffColorFilter(
                ContextCompat.getColor(mContext, R.color.ui_on_primary), PorterDuff.Mode.SRC_IN));
        innerIconPaint.setAntiAlias(true);
        innerIconPaint.setFilterBitmap(true);

        isAuto = true;
        mRockerBitmap = scaleBitmap(getBitmap(getContext(), R.drawable.ic_lock_close));
        srcRect = new Rect(0, 0, mRockerBitmap.getWidth(), mRockerBitmap.getHeight());
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);

        if (dstRect == null) {      // 只需要测量一次即可
            int size = getMeasuredWidth();
            setMeasuredDimension(size, size);

            innerCenterX = (float)size / 2;
            innerCenterY = (float)size / 2;
            viewCenterX = (float)size / 2;
            viewCenterY = (float)size / 2;
            outerCircleRadius = size / 2;
            innerCircleRadius = size / 5;
            dstRect = new Rect(
                    (int) (innerCenterX - mRockerBitmap.getWidth()),
                    (int) (innerCenterY - mRockerBitmap.getHeight()),
                    (int) (innerCenterX + mRockerBitmap.getWidth()),
                    (int) (innerCenterY + mRockerBitmap.getHeight()));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        float outlineRadius = outerCircleRadius - padBorderPaint.getStrokeWidth();
        canvas.drawCircle(viewCenterX, viewCenterY, outlineRadius, outerCirclePaint);
        canvas.drawCircle(viewCenterX, viewCenterY, outlineRadius, padBorderPaint);

        float hintOffset = outlineRadius * 0.73f;
        drawDirectionHint(canvas, directionHints[0], viewCenterX, viewCenterY - hintOffset);
        drawDirectionHint(canvas, directionHints[1], viewCenterX + hintOffset, viewCenterY);
        drawDirectionHint(canvas, directionHints[2], viewCenterX, viewCenterY + hintOffset);
        drawDirectionHint(canvas, directionHints[3], viewCenterX - hintOffset, viewCenterY);
        canvas.drawCircle(innerCenterX, innerCenterY, innerCircleRadius, innerCirclePaint);
        canvas.drawBitmap(mRockerBitmap, srcRect, dstRect, innerIconPaint);
    }

    private void drawDirectionHint(Canvas canvas, Drawable icon, float x, float y) {
        if (icon == null) return;
        int halfSize = Math.round(7 * getResources().getDisplayMetrics().density);
        int centerX = Math.round(x);
        int centerY = Math.round(y);
        icon.setBounds(centerX - halfSize, centerY - halfSize, centerX + halfSize, centerY + halfSize);
        icon.draw(canvas);
    }

    @Override
    public boolean performClick() {
        // Calls the super implementation, which generates an AccessibilityEvent
        // and calls the onClick() listener on the view, if any
        super.performClick();

        // Handle the action for the custom click here

        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = event.getPointerId(0);
                isClick = Math.hypot(event.getX() - innerCenterX, event.getY() - innerCenterY)
                        <= innerCircleRadius;
                return true;
            case MotionEvent.ACTION_MOVE:
                int index = event.findPointerIndex(activePointerId);
                if (index >= 0) {
                    moveToPosition(event.getX(index), event.getY(index));
                    isClick = false;
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                isClick = false;
                break;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
                if (event.getPointerId(event.getActionIndex()) != activePointerId) break;
                activePointerId = -1;
                if (isClick) {
                    isClick = false;
                    toggleLockCtrl();
                    invalidate();
                    performClick();
                }
                if (!isAuto) moveToPosition(viewCenterX, viewCenterY);
                break;
            case MotionEvent.ACTION_CANCEL:
                if (activePointerId < 0) break;
                activePointerId = -1;
                isClick = false;
                moveToPosition(viewCenterX, viewCenterY);
                break;
        }

        return true;
    }

    private void moveToPosition(float x, float y) {
        double travelRadius = outerCircleRadius - innerCircleRadius;
        if (travelRadius <= 0) return;
        double east = x - viewCenterX;
        double north = viewCenterY - y;
        double distance = Math.hypot(east, north);
        double scale = distance > travelRadius ? travelRadius / distance : 1;
        setHandlePosition((float) (viewCenterX + east * scale), (float) (viewCenterY - north * scale));
        double angle = Math.toDegrees(Math.atan2(north, east));
        if (mListener != null) mListener.clickAngleInfo(true, angle, Math.min(1, distance / travelRadius));
    }

    void resetPosition() {
        activePointerId = -1;
        isClick = false;
        setHandlePosition(viewCenterX, viewCenterY);
    }

    private void setHandlePosition(float x, float y) {
        innerCenterX = x;
        innerCenterY = y;
        if (dstRect == null) return;
        dstRect.set(
                (int) (innerCenterX - mRockerBitmap.getWidth()),
                (int) (innerCenterY - mRockerBitmap.getHeight()),
                (int) (innerCenterX + mRockerBitmap.getWidth()),
                (int) (innerCenterY + mRockerBitmap.getHeight()));

        invalidate();
    }

    private static Bitmap getBitmap(VectorDrawable vectorDrawable) {
        Bitmap bitmap = Bitmap.createBitmap(vectorDrawable.getIntrinsicWidth(),
                vectorDrawable.getIntrinsicHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        vectorDrawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
        vectorDrawable.draw(canvas);
        return bitmap;
    }

    private static Bitmap getBitmap(Context context, int drawableId) {
        Drawable drawable = ContextCompat.getDrawable(context, drawableId);
        if (drawable instanceof BitmapDrawable) {
            return BitmapFactory.decodeResource(context.getResources(), drawableId);
        } else if (drawable instanceof VectorDrawable) {
            return getBitmap((VectorDrawable) drawable);
        } else {
            throw new IllegalArgumentException("unsupported drawable type");
        }
    }

    private Bitmap scaleBitmap(Bitmap bitmap) {
        Matrix mMatrix = new Matrix();
        mMatrix.postScale(0.45f,0.45f);
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), mMatrix,true);
    }

    private void toggleLockCtrl() {
        Bitmap bitmap;

        isAuto = !isAuto;

        if (isAuto) {
            bitmap = getBitmap(getContext(), R.drawable.ic_lock_close);
        } else {
            bitmap = getBitmap(getContext(), R.drawable.ic_lock_open);
        }

        if (mRockerBitmap != null) {
            mRockerBitmap.recycle();
        }
        mRockerBitmap = scaleBitmap(bitmap);
        srcRect.set(0, 0, mRockerBitmap.getWidth(), mRockerBitmap.getHeight());

        dstRect = new Rect(
                (int) (innerCenterX - mRockerBitmap.getWidth()),
                (int) (innerCenterY - mRockerBitmap.getHeight()),
                (int) (innerCenterX + mRockerBitmap.getWidth()),
                (int) (innerCenterY + mRockerBitmap.getHeight()));
    }

    public void setListener(RockerViewClickListener mListener) {
        this.mListener = mListener;
    }

    public interface RockerViewClickListener {
        /**
         * 点击的角度信息
         */
        void clickAngleInfo(boolean auto, double angle, double r);
    }
}
