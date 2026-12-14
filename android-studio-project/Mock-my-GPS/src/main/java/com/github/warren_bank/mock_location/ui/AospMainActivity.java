package com.github.warren_bank.mock_location.ui;

import com.github.warren_bank.mock_location.R;
import com.github.warren_bank.mock_location.data_model.BookmarkItem;
import com.github.warren_bank.mock_location.data_model.LocPoint;
import com.github.warren_bank.mock_location.data_model.SharedPrefs;
import com.github.warren_bank.mock_location.security_model.RuntimePermissions;
import com.github.warren_bank.mock_location.service.LocationService;
import com.github.warren_bank.mock_location.ui.interfaces.RuntimePermissionsListener;
import com.github.warren_bank.mock_location.ui.interfaces.RuntimePermissionsRequester;

import android.Manifest;
import android.app.ActivityGroup;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.FrameLayout;
import com.github.warren_bank.mock_location.service.looper.LocationThreadManager;
import java.util.Locale;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.TabHost;
import android.widget.TabWidget;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;

public class AospMainActivity extends ActivityGroup implements RuntimePermissionsRequester, RuntimePermissions.RuntimePermissionsListener {
    private static final int REQUEST_VOICE = 701;
    private TabHost tabHost;
    private View statusDot;
    private TextView statusTitle;
    private TextView statusDetail;
    private View stopButton;
    private GradientDrawable statusBackground;
    private Boolean showingActive;
    private RuntimePermissionsListener permissionTarget;
    private final Handler handler = new Handler();
    private Intent pendingVoice;
    private String pendingMapLink;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            renderStatus();
            handler.postDelayed(this, 500);
        }
    };

    // =============================================================================================
    // Lifecycle Events:
    // =============================================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tabHost = (TabHost) findViewById(android.R.id.tabhost);
        tabHost.setup(getLocalActivityManager());
        statusDot = findViewById(R.id.mock_status_dot);
        statusTitle = (TextView) findViewById(R.id.mock_status_title);
        statusDetail = (TextView) findViewById(R.id.mock_status_detail);
        stopButton = findViewById(R.id.mock_status_stop);
        if (Build.VERSION.SDK_INT >= 14) ((android.widget.Button) stopButton).setAllCaps(false);
        statusBackground = new GradientDrawable();
        statusBackground.setShape(GradientDrawable.OVAL);
        statusDot.setBackgroundDrawable(statusBackground);
        if (Build.VERSION.SDK_INT >= 19) {
            statusTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        stopButton.setOnClickListener(v -> {
            if (getCurrentActivity() instanceof FixedPositionActivity) {
                ((FixedPositionActivity) getCurrentActivity()).cancelPending();
            }
            LocationService.doStop(this, true);
        });

        String tab_1_tag = getString(R.string.MainActivity_tab_1_tag);
        String tab_2_tag = getString(R.string.MainActivity_tab_2_tag);

        String tab_1_label = getString(R.string.mock_map_tab);
        String tab_2_label = getString(R.string.mock_map_trip);

        tabHost.addTab(tabHost.newTabSpec(tab_1_tag).setIndicator(tabIndicator(tab_1_label)).setContent(new Intent(this, FixedPositionActivity.class)));
        tabHost.addTab(tabHost.newTabSpec(tab_2_tag).setIndicator(tabIndicator(tab_2_label)).setContent(new Intent(this, TripSimulationActivity.class)));
        tabHost.getTabWidget().setPadding(dp(16), 0, dp(16), 0);
        if (Build.VERSION.SDK_INT >= 8) {
            tabHost.getTabWidget().setStripEnabled(false);
            tabHost.getTabWidget().setDividerDrawable(null);
        }
        tabHost.setOnTabChangedListener(tag -> renderStatus());
        renderStatus();

        final Intent intent = getIntent();
        if (intent == null)
            return;

        String currentTabTag = getCurrentTabTag(intent);
        if (currentTabTag != null) {
            tabHost.setCurrentTabByTag(currentTabTag);
        }

        acceptSharedMap(intent);
        showToast(intent);
        if (pendingMapLink == null) requestPermissions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(refresh);
        refresh.run();
        deliverVoiceResult();
        deliverSharedMap();
    }

    @Override
    public void onBackPressed() {
        if (getCurrentActivity() instanceof FixedPositionActivity
            && ((FixedPositionActivity) getCurrentActivity()).dismissMap()) return;
        if (Build.VERSION.SDK_INT >= 5) super.onBackPressed();
        else finish();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String tag = getCurrentTabTag(intent);
        if (tag != null) tabHost.setCurrentTabByTag(tag);
        acceptSharedMap(intent);
        deliverSharedMap();
        showToast(intent);
    }

    private void acceptSharedMap(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return;
        CharSequence value = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (value == null) return;
        pendingMapLink = value.toString();
        tabHost.setCurrentTab(0);
    }

    private void deliverSharedMap() {
        if (pendingMapLink == null || !(getCurrentActivity() instanceof FixedPositionActivity)) return;
        String link = pendingMapLink;
        pendingMapLink = null;
        handler.post(() -> {
            if (getCurrentActivity() instanceof FixedPositionActivity) {
                ((FixedPositionActivity) getCurrentActivity()).importGoogleMap(link);
            }
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private View tabIndicator(String label) {
        FrameLayout container = new FrameLayout(this);
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextColor(getResources().getColor(R.color.mock_ink));
        text.setTextSize(15);
        text.setGravity(Gravity.CENTER);
        text.setMinHeight(dp(48));
        text.setPadding(dp(8), dp(4), dp(8), dp(4));
        text.setBackgroundResource(R.drawable.mock_tab);
        text.setDuplicateParentStateEnabled(true);
        container.addView(text, new FrameLayout.LayoutParams(-1, -2));
        return container;
    }

    private void renderStatus() {
        boolean active = LocationService.isStarted();
        LocationThreadManager session = LocationService.getLocationThreadManager();
        if (showingActive == null || showingActive != active) {
            showingActive = active;
            statusTitle.setText(active ? R.string.mock_on : R.string.mock_off);
            statusBackground.setColor(getResources().getColor(active ? R.color.mock_active : R.color.mock_idle));
            statusDot.invalidate();
            statusDetail.setVisibility(active ? View.VISIBLE : View.GONE);
            stopButton.setVisibility(active ? View.VISIBLE : View.GONE);
        }
        CharSequence detail = getText(active ? R.string.mock_active_detail : R.string.mock_idle_detail);
        if (active && session != null) {
            LocPoint point = session.getCurrentLocPoint();
            if (point != null) {
                detail = String.format(Locale.US, "%.5f, %.5f", point.getLatitude(), point.getLongitude());
            }
            long deadline = session.getDeadline();
            if (deadline > 0) {
                long seconds = Math.max(0, (deadline - SystemClock.elapsedRealtime() + 999) / 1000);
                String remaining = seconds >= 3600
                    ? String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                    : String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
                detail += "  ·  " + getString(R.string.mock_timer_remaining, remaining);
            } else if (session.isFlyMode() && session.getStopDelay() > 0) {
                long minutes = Math.max(1, (session.getStopDelay() + 59_999) / 60_000);
                detail += "  ·  " + getString(R.string.mock_timer_after_trip, getString(R.string.mock_timer_duration, minutes));
            }
        }
        if (!TextUtils.equals(detail, statusDetail.getText())) statusDetail.setText(detail);
        if (getCurrentActivity() instanceof FixedPositionActivity) {
            ((FixedPositionActivity) getCurrentActivity()).refreshSession();
        } else if (getCurrentActivity() instanceof TripSimulationActivity) {
            ((TripSimulationActivity) getCurrentActivity()).refreshSession();
        }
    }

    void launchVoice(Intent intent) {
        startActivityForResult(intent, REQUEST_VOICE);
    }

    private void deliverVoiceResult() {
        if (pendingVoice == null || !(getCurrentActivity() instanceof FixedPositionActivity)) return;
        Intent data = pendingVoice;
        pendingVoice = null;
        handler.post(() -> {
            if (getCurrentActivity() instanceof FixedPositionActivity) {
                ((FixedPositionActivity) getCurrentActivity()).onVoiceResult(RESULT_OK, data);
            }
        });
    }

    private String getCurrentTabTag(Intent intent) {
        return intent.getStringExtra(getString(R.string.MainActivity_extra_current_tab_tag));
    }

    private void showToast(Intent intent) {
        String text = intent.getStringExtra(getString(R.string.MainActivity_extra_toast));
        if (text == null)
            return;

        Toast.makeText(AospMainActivity.this, text, Toast.LENGTH_LONG).show();
    }

    protected void requestPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 0);
            }
        }
    }

    // =============================================================================================
    // ActionBar:
    // =============================================================================================

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (Build.VERSION.SDK_INT >= 11 && getActionBar() != null) {
            getActionBar().setDisplayShowHomeEnabled(false);
        }

        getMenuInflater().inflate(R.menu.activity_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem menuItem) {
        switch(menuItem.getItemId()) {
            case R.id.menu_start_preferences: {
                startPreferences();
                return true;
            }
            case R.id.menu_start_bookmarks: {
                startBookmarks();
                return true;
            }
            case R.id.menu_save_bookmarkitem: {
                saveBookmarkItem();
                return true;
            }
            default: {
                return super.onOptionsItemSelected(menuItem);
            }
        }
    }

    private void startPreferences() {
        Intent intent = new Intent(AospMainActivity.this, PreferencesActivity.class);
        startActivity(intent);
    }

    private void startBookmarks() {
        Intent intent = new Intent(AospMainActivity.this, BookmarksActivity.class);
        startActivity(intent);
    }

    private void startSaveBookmark(LocPoint point) {
        String title = getExistingBookmark(point);
        if (title != null) {
            Toast.makeText(AospMainActivity.this, getString(R.string.error_bookmarkitem_exists, title), Toast.LENGTH_SHORT).show();
            return;
        }

        double lat = point.getLatitude();
        double lon = point.getLongitude();

        Intent intent = new Intent(AospMainActivity.this, BookmarksActivity.class);
        intent.putExtra(getString(R.string.BookmarksActivity_extra_add_lat), lat);
        intent.putExtra(getString(R.string.BookmarksActivity_extra_add_lon), lon);
        startActivity(intent);
    }

    private String getExistingBookmark(LocPoint point) {
        ArrayList<BookmarkItem> arrayList = SharedPrefs.getBookmarkItems(AospMainActivity.this);
        int index = BookmarkItem.indexOf(arrayList, point.getLatitude(), point.getLongitude());

        return (index == -1) ? null : arrayList.get(index).title;
    }

    private void saveBookmarkItem() {
        String tab_1_tag = getString(R.string.MainActivity_tab_1_tag);
        String tab_2_tag = getString(R.string.MainActivity_tab_2_tag);

        String current_tag = tabHost.getCurrentTabTag();
        View   current_tab = tabHost.getCurrentView();

        TextView origin_view      = null;
        TextView destination_view = null;
        LocPoint origin           = null;
        LocPoint destination      = null;

        if (current_tag.equals(tab_2_tag)) {
            // TripSimulationActivity
            origin_view      = (TextView) current_tab.findViewById(R.id.input_trip_origin);
            destination_view = (TextView) current_tab.findViewById(R.id.input_trip_destination);
        }
        else {
            // FixedPositionActivity
            if (getCurrentActivity() instanceof FixedPositionActivity) {
                origin = ((FixedPositionActivity) getCurrentActivity()).selectedPoint();
            }
        }

        if (origin_view != null) {
            origin = getPointFromTextView(origin_view);
        }
        if (destination_view != null) {
            destination = getPointFromTextView(destination_view);
        }

        if ((origin == null) && (destination == null)) {
            Toast.makeText(AospMainActivity.this, getString(R.string.error_missing_required_value), Toast.LENGTH_SHORT).show();
            return;
        }

        if ((origin != null) && (destination != null)) {
            saveBookmarkItemTab2(origin, destination);
            return;
        }

        if (origin != null) {
            startSaveBookmark(origin);
            return;
        }

        if (destination != null) {
            startSaveBookmark(destination);
            return;
        }
    }

    private LocPoint getPointFromTextView(TextView view) {
        LocPoint point = null;
        String text    = view.getText().toString();
        try {
            point = new LocPoint(text);
        }
        catch(NumberFormatException e) {}
        return point;
    }

    private void saveBookmarkItemTab2(LocPoint origin, LocPoint destination) {
        AlertDialog.Builder builder = new AlertDialog.Builder(AospMainActivity.this);
        builder.setTitle(R.string.save_bookmark_menu_title);
        builder.setItems(R.array.save_bookmark_menu_options, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                switch (which + 1) {
                    case 1:
                        // origin
                        dialog.dismiss();
                        startSaveBookmark(origin);
                        break;
                    case 2:
                        // destination
                        dialog.dismiss();
                        startSaveBookmark(destination);
                        break;
                    default:
                        dialog.cancel();
                        break;
                }
            }
        });
        builder.show();
    }

    // =============================================================================================
    // Runtime Permissions
    // =============================================================================================

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        RuntimePermissions.onRequestPermissionsResult(/* activity */ AospMainActivity.this, /* listener */ AospMainActivity.this, requestCode, permissions, grantResults);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_VOICE) {
            if (resultCode == RESULT_OK) {
                pendingVoice = data == null ? new Intent() : data;
                deliverVoiceResult();
            }
            return;
        }
        RuntimePermissions.onActivityResult(/* activity */ AospMainActivity.this, /* listener */ AospMainActivity.this, requestCode, resultCode, data);
    }

    // =============================================================================================
    // interface implementation: RuntimePermissionsRequester
    // =============================================================================================

    public void requestRuntimePermissions() {
        if (!(getCurrentActivity() instanceof RuntimePermissionsListener)) return;
        permissionTarget = (RuntimePermissionsListener) getCurrentActivity();
        RuntimePermissions.requestPermissions(/* activity */ AospMainActivity.this, /* listener */ AospMainActivity.this);
    }

    // =============================================================================================
    // interface implementation: RuntimePermissions.RuntimePermissionsListener
    // =============================================================================================

    public void onPermissionsGranted() {
        RuntimePermissionsListener listener = permissionTarget;
        permissionTarget = null;
        if (listener != null && listener == getCurrentActivity()) listener.doStart();
    }

    public void onPermissionsDenied(String[] permissions) {
        RuntimePermissionsListener listener = permissionTarget;
        permissionTarget = null;
        if (listener instanceof FixedPositionActivity) {
            ((FixedPositionActivity) listener).onPermissionDenied();
            return;
        }
        String text = "The following list contains required permissions that are not yet granted:\n  " + TextUtils.join("\n  ", permissions);
        Toast.makeText(AospMainActivity.this, text, Toast.LENGTH_LONG).show();
    }
}
