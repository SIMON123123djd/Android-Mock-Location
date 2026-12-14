package com.github.warren_bank.mock_location.ui;

import com.github.warren_bank.mock_location.R;
import com.github.warren_bank.mock_location.data_model.BookmarkItem;
import com.github.warren_bank.mock_location.data_model.LocPoint;
import com.github.warren_bank.mock_location.data_model.SharedPrefs;
import com.github.warren_bank.mock_location.security_model.RuntimePermissions;
import com.github.warren_bank.mock_location.service.LocationService;
import com.github.warren_bank.mock_location.service.looper.LocationThreadManager;
import com.github.warren_bank.mock_location.ui.interfaces.RuntimePermissionsListener;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.github.warren_bank.mock_location.ui.components.StreetMapView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class FixedPositionActivity extends Activity implements RuntimePermissionsListener {
    private static final String HOME = "home";
    private static final String WORK = "work";
    private static final long MINUTE = 60_000L;
    private static final long FIX_MAX_AGE = 30_000L;
    private static final String COORDINATE_PAIR =
        "[+-]?(?:[0-9.]+(?:[eE][+-]?[0-9]+)?|NaN|Infinity)\\s*,\\s*[+-]?(?:[0-9.]+(?:[eE][+-]?[0-9]+)?|NaN|Infinity)";

    private final Handler main = new Handler();
    private StreetMapView map;
    private boolean mapOpen;
    private LocPoint beforeMap;
    private String beforeMapLabel;
    private TextView homeTitle;
    private TextView homeCaption;
    private Button usePin;
    private LocPoint selection;
    private String selectionLabel;
    private TextView selectionTitle;
    private TextView selectionCaption;
    private Button submit;
    private SharedPreferences places;
    private LocationManager locationManager;
    private LocationListener fixListener;
    private final Runnable fixTimeout = this::handleFixTimeout;
    private long nextDelay = -1;
    private Runnable permissionAction;
    private boolean visible;
    private int lookupVersion;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_fixed_position);
        submit = (Button) findViewById(R.id.button_toggle_state);
        usePin = (Button) findViewById(R.id.button_map_apply);
        homeTitle = (TextView) findViewById(R.id.location_home_title);
        homeCaption = (TextView) findViewById(R.id.location_home_caption);
        selectionTitle = (TextView) findViewById(R.id.map_selection_title);
        selectionCaption = (TextView) findViewById(R.id.map_selection_caption);
        places = getSharedPreferences("quick_places", MODE_PRIVATE);
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (state != null) {
            selection = parsePoint(state.getString("location"));
            selectionLabel = state.getString("locationLabel");
            if (state.containsKey("nextDelay")) nextDelay = state.getLong("nextDelay");
        } else if (LocationService.isStarted()) {
            selection = LocationService.getLocationThreadManager().getCurrentLocPoint();
        } else if (SharedPrefs.hasTripOrigin(this)) {
            LocPoint previous = SharedPrefs.getTripOrigin(this);
            if (previous.isValid()) selection = previous;
        }

        setupButtons();
        arrangeMap(getResources().getConfiguration());
        select(selection, selectionLabel, true);
        if (state != null && state.getBoolean("mapOpen")) {
            openMap();
            beforeMap = parsePoint(state.getString("beforeMap"));
            beforeMapLabel = state.getString("beforeMapLabel");
        }
    }

    private void openMap() {
        if (mapOpen) return;
        cancelPending();
        mapOpen = true;
        beforeMap = selection;
        beforeMapLabel = selectionLabel;
        findViewById(R.id.location_home).setVisibility(View.GONE);
        findViewById(R.id.pin_screen).setVisibility(View.VISIBLE);

        FrameLayout frame = (FrameLayout) findViewById(R.id.map_frame);
        if (Build.VERSION.SDK_INT >= 19) {
            map = new StreetMapView(this);
            frame.addView(map, new FrameLayout.LayoutParams(-1, -1));
            findViewById(R.id.map_fallback).setVisibility(View.GONE);
            map.open(new StreetMapView.Listener() {
                @Override public void onPinSelected(LocPoint point) {
                    cancelPending();
                    select(point, null, false);
                }
                @Override public void onAttributionRequested() {
                    openExternal(Uri.parse("https://www.openstreetmap.org/copyright"));
                }
            });
        } else {
            findViewById(R.id.button_map_zoom_in).setVisibility(View.GONE);
            findViewById(R.id.button_map_zoom_out).setVisibility(View.GONE);
        }
        if (Build.VERSION.SDK_INT >= 21) frame.setClipToOutline(true);
        select(selection, selectionLabel, true);
        findViewById(R.id.button_close_map).requestFocus();
    }

    boolean dismissMap() {
        if (!mapOpen) return false;
        closeMap(false);
        return true;
    }

    private void closeMap(boolean keepPin) {
        cancelPending();
        mapOpen = false;
        destroyMap();
        findViewById(R.id.pin_screen).setVisibility(View.GONE);
        findViewById(R.id.location_home).setVisibility(View.VISIBLE);
        if (!keepPin) select(beforeMap, beforeMapLabel, false);
        beforeMap = null;
        beforeMapLabel = null;
        findViewById(keepPin ? R.id.button_toggle_state : R.id.button_open_map).requestFocus();
    }

    private void setupButtons() {
        submit.setOnClickListener(v -> {
            if (selection != null) startAt(selection, selectionLabel);
        });
        findViewById(R.id.button_search).setOnClickListener(v -> showSearch());
        findViewById(R.id.button_voice).setOnClickListener(v -> listen());
        findViewById(R.id.button_here).setOnClickListener(v -> keepHere(false));
        findViewById(R.id.button_home_place).setOnClickListener(v -> usePlace(HOME, false));
        findViewById(R.id.button_work_place).setOnClickListener(v -> usePlace(WORK, false));
        findViewById(R.id.button_open_map).setOnClickListener(v -> openMap());
        findViewById(R.id.button_close_map).setOnClickListener(v -> dismissMap());
        findViewById(R.id.button_map_search_expanded).setOnClickListener(v -> showSearch());
        usePin.setOnClickListener(v -> {
            if (selection != null) closeMap(true);
        });
        findViewById(R.id.button_map_more).setOnClickListener(v -> showMore());
        findViewById(R.id.button_map_zoom_in).setOnClickListener(v -> zoomMap(true));
        findViewById(R.id.button_map_zoom_out).setOnClickListener(v -> zoomMap(false));
        if (Build.VERSION.SDK_INT >= 14) {
            for (int id : new int[]{R.id.button_toggle_state, R.id.button_search, R.id.button_voice, R.id.button_here,
                R.id.button_home_place, R.id.button_work_place, R.id.button_open_map, R.id.button_close_map,
                R.id.button_map_search_expanded, R.id.button_map_apply, R.id.button_map_more,
                R.id.button_map_zoom_in, R.id.button_map_zoom_out}) {
                Button button = (Button) findViewById(id);
                button.setAllCaps(false);
                if (Build.VERSION.SDK_INT >= 21 && id == R.id.button_open_map) button.setElevation(dp(3));
            }
        }
    }

    private boolean wideLayout;
    private LinearLayout side;
    private ScrollView sideScroll;
    private View searchRow;
    private View quickRow;
    private View pinDock;

    private void arrangeMap(Configuration configuration) {
        LinearLayout root = (LinearLayout) findViewById(R.id.pin_screen);
        View frame = findViewById(R.id.map_frame);
        if (searchRow == null) {
            searchRow = findViewById(R.id.map_search_row);
            quickRow = findViewById(R.id.map_quick_row);
            pinDock = findViewById(R.id.map_pin_dock);
        }
        boolean wide = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            && getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density >= 560;
        if (wide == wideLayout) return;
        wideLayout = wide;
        if (wide) {
            LinearLayout.LayoutParams tools = (LinearLayout.LayoutParams) searchRow.getLayoutParams();
            LinearLayout.LayoutParams shortcuts = (LinearLayout.LayoutParams) quickRow.getLayoutParams();
            LinearLayout.LayoutParams dock = (LinearLayout.LayoutParams) pinDock.getLayoutParams();
            root.removeView(searchRow);
            root.removeView(quickRow);
            root.removeView(pinDock);
            root.setOrientation(LinearLayout.HORIZONTAL);
            frame.setLayoutParams(new LinearLayout.LayoutParams(0, -1, 1));
            sideScroll = new ScrollView(this);
            side = new LinearLayout(this);
            sideScroll.addView(side, new ScrollView.LayoutParams(-1, -2));
            side.setOrientation(LinearLayout.VERTICAL);
            side.setPadding(dp(12), 0, 0, 0);
            side.addView(searchRow, tools);
            side.addView(quickRow, shortcuts);
            side.addView(pinDock, dock);
            root.addView(sideScroll, new LinearLayout.LayoutParams(dp(252), -1));
        } else {
            side.removeAllViews();
            root.removeView(sideScroll);
            side = null;
            sideScroll = null;
            root.setOrientation(LinearLayout.VERTICAL);
            root.addView(searchRow, 0);
            frame.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
            root.addView(quickRow);
            root.addView(pinDock);
        }
        if (Build.VERSION.SDK_INT >= 19 && map != null) frame.post(() -> {
            if (map != null) map.refreshSize();
        });
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        arrangeMap(configuration);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void zoomMap(boolean closer) {
        if (Build.VERSION.SDK_INT >= 19 && map != null) map.zoom(closer);
    }

    private void showSearch() {
        cancelPending();
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setHint(R.string.mock_map_search_hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        FrameLayout container = new FrameLayout(this);
        container.setPadding(dp(20), dp(8), dp(20), 0);
        field.setBackgroundResource(R.drawable.mock_input);
        field.setPadding(dp(12), dp(12), dp(12), dp(12));
        container.addView(field, new FrameLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(getParent()).setTitle(R.string.mock_map_search)
            .setView(container).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mock_map_find, null).create();
        Runnable search = () -> {
            String query = field.getText().toString().trim();
            if (query.length() == 0) {
                field.setError(getString(R.string.mock_address_empty));
                return;
            }
            if (query.matches(COORDINATE_PAIR) && parsePoint(query) == null) {
                field.setError(getString(R.string.mock_invalid_coords));
                return;
            }
            dialog.dismiss();
            lookUp(query, (point, label) -> select(point, label, true));
        };
        field.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            search.run();
            return true;
        });
        field.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> search.run());
    }

    private void showMore() {
        cancelPending();
        long delay = LocationService.isStarted() ? LocationService.getLocationThreadManager().getStopDelay() : selectedDelay();
        String timer = getString(R.string.mock_timer_value, delay == 0
            ? getString(R.string.mock_timer_off) : minutesLabel(delay));
        new AlertDialog.Builder(getParent()).setItems(new String[]{timer, getString(R.string.mock_edit_places),
            getString(R.string.mock_google_open)}, (dialog, index) -> {
                if (index == 0) chooseTimer();
                else if (index == 1) new AlertDialog.Builder(getParent()).setTitle(R.string.mock_edit_places)
                    .setItems(new String[]{placeLabel(HOME), placeLabel(WORK)},
                        (edit, choice) -> editPlace(choice == 0 ? HOME : WORK)).show();
                else if (selection == null) openExternal(Uri.parse("https://www.google.com/maps"));
                else openExternal(Uri.parse("https://www.google.com/maps/search/").buildUpon()
                    .appendQueryParameter("api", "1").appendQueryParameter("query",
                        selection.getLatitude() + "," + selection.getLongitude()).build());
            }).show();
    }

    private void openExternal(Uri uri) {
        Intent intent = new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE);
        if ("www.google.com".equals(uri.getHost())) {
            try {
                startActivity(new Intent(intent).setPackage("com.google.android.apps.maps"));
                return;
            } catch (ActivityNotFoundException ignored) {}
        }
        try { startActivity(intent); }
        catch (ActivityNotFoundException error) { message(R.string.mock_map_no_browser); }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        if (selection != null) state.putString("location", selection.toString());
        state.putString("locationLabel", selectionLabel);
        state.putBoolean("mapOpen", mapOpen);
        if (beforeMap != null) state.putString("beforeMap", beforeMap.toString());
        state.putString("beforeMapLabel", beforeMapLabel);
        state.putLong("nextDelay", nextDelay);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        if (Build.VERSION.SDK_INT >= 19 && map != null) map.onResume();
        refreshSession();
    }

    @Override
    protected void onPause() {
        visible = false;
        cancelPending();
        if (Build.VERSION.SDK_INT >= 19 && map != null) map.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyMap();
        super.onDestroy();
    }

    private void destroyMap() {
        if (map != null) {
            ViewGroup parent = (ViewGroup) map.getParent();
            if (parent != null) parent.removeView(map);
            map.destroy();
            map = null;
        }
    }

    void refreshSession() {
        boolean active = LocationService.isStarted();
        String action = getString(active ? R.string.mock_update : R.string.mock_start);
        if (!action.contentEquals(submit.getText())) submit.setText(action);
        submit.setVisibility(selection == null ? View.GONE : View.VISIBLE);
        usePin.setEnabled(selection != null);
    }

    private long selectedDelay() {
        return nextDelay < 0 ? LocationService.defaultStopDelay(this) : nextDelay;
    }

    private String minutesLabel(long delay) {
        return getString(R.string.mock_timer_duration, Math.max(1, (delay + MINUTE - 1) / MINUTE));
    }

    private void chooseTimer() {
        cancelPending();
        String[] labels = {getString(R.string.mock_timer_manual), minutesLabel(15 * MINUTE),
            minutesLabel(60 * MINUTE), minutesLabel(120 * MINUTE), getString(R.string.mock_timer_custom)};
        long[] delays = {0, 15 * MINUTE, 60 * MINUTE, 120 * MINUTE};
        new AlertDialog.Builder(this).setTitle(R.string.mock_timer).setItems(labels, (dialog, index) -> {
            if (index < delays.length) {
                applyTimer(delays[index]);
                return;
            }
            EditText minutes = new EditText(this);
            minutes.setHint(R.string.mock_timer_minutes);
            minutes.setInputType(InputType.TYPE_CLASS_NUMBER);
            AlertDialog custom = new AlertDialog.Builder(this).setTitle(R.string.mock_timer_custom)
                .setView(minutes).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.mock_save, null).create();
            custom.show();
            custom.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    int count = Integer.parseInt(minutes.getText().toString());
                    if (count < 1 || count > 10_080) throw new NumberFormatException();
                    applyTimer(count * MINUTE);
                    custom.dismiss();
                } catch (NumberFormatException error) {
                    minutes.setError(getString(R.string.mock_timer_invalid));
                }
            });
        }).show();
    }

    private void applyTimer(long delay) {
        nextDelay = delay;
        if (LocationService.isStarted()) LocationService.getLocationThreadManager().setStopDelay(delay);
        refreshSession();
    }

    private void listen() {
        cancelPending();
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.mock_voice_prompt));
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try {
            ((AospMainActivity) getParent()).launchVoice(intent);
        } catch (ActivityNotFoundException | SecurityException error) {
            message(R.string.mock_voice_unavailable);
        }
    }

    void onVoiceResult(int result, Intent data) {
        if (result != RESULT_OK) return;
        ArrayList<String> phrases = data == null ? null : data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (phrases == null || phrases.isEmpty() || phrases.get(0) == null || phrases.get(0).trim().length() == 0) {
            message(R.string.mock_voice_empty);
            return;
        }
        String phrase = phrases.get(0).trim();
        String command = phrase.toLowerCase(Locale.US).replaceFirst("[.!?]+$", "")
            .replaceAll("\\s+", " ");
        if (command.equals("keep it here") || command.equals("here") || command.equals("use my current location")) {
            keepHere(true);
        } else if (command.equals(HOME) || command.equals("go home")) {
            usePlace(HOME, true);
        } else if (command.equals(WORK) || command.equals("go to work")) {
            usePlace(WORK, true);
        } else {
            String address = phrase.replaceFirst("(?i)^(?:set (?:my )?location to|take me to)\\s+", "");
            lookUp(address, this::startAt);
        }
    }

    private void usePoint(LocPoint point, String label, boolean start) {
        if (start) startAt(point, label);
        else select(point, label, true);
    }

    private void keepHere(boolean start) {
        cancelPending();
        if (LocationService.isStarted()) {
            LocationThreadManager manager = LocationService.getLocationThreadManager();
            LocPoint current = manager.getCurrentLocPoint();
            if (current != null) {
                if (start) {
                    manager.keepHere();
                    SharedPrefs.putTripOrigin(this, current);
                }
                select(current, getString(R.string.mock_map_here), true);
                return;
            }
        }
        withLocationPermission(() -> findDeviceLocation(start));
    }

    private void findDeviceLocation(boolean start) {
        cancelPending();
        if (LocationService.isStarted()) {
            keepHere(start);
            return;
        }
        if (checkCallingOrSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            onPermissionDenied();
            return;
        }
        try {
            List<String> providers = locationManager.getProviders(true);
            Location newest = null;
            for (String provider : providers) {
                Location location = locationManager.getLastKnownLocation(provider);
                if (isUsableFix(location) && (newest == null || location.getTime() > newest.getTime())) newest = location;
            }
            if (newest != null) {
                usePoint(new LocPoint(newest.getLatitude(), newest.getLongitude()), getString(R.string.mock_map_here), start);
                return;
            }
            fixListener = new LocationListener() {
                @Override public void onLocationChanged(Location location) {
                    if (fixListener != this || !isUsableFix(location)) return;
                    clearLocationRequest();
                    if (LocationService.isStarted()) keepHere(start);
                    else usePoint(new LocPoint(location.getLatitude(), location.getLongitude()),
                        getString(R.string.mock_map_here), start);
                }
                @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
                @Override public void onProviderEnabled(String provider) {}
                @Override public void onProviderDisabled(String provider) {}
            };
            boolean requested = false;
            for (String provider : providers) {
                if ("passive".equals(provider)) continue;
                try {
                    locationManager.requestLocationUpdates(provider, 0, 0, fixListener, getMainLooper());
                    requested = true;
                } catch (IllegalArgumentException ignored) {}
            }
            if (!requested) {
                handleFixTimeout();
                return;
            }
            message(R.string.mock_finding_here);
            main.postDelayed(fixTimeout, 15_000);
        } catch (SecurityException error) {
            clearLocationRequest();
            onPermissionDenied();
        } catch (RuntimeException error) {
            handleFixTimeout();
        }
    }

    private boolean isUsableFix(Location location) {
        if (location == null) return false;
        if (Build.VERSION.SDK_INT >= 31 ? location.isMock() : Build.VERSION.SDK_INT >= 18 && location.isFromMockProvider()) {
            return false;
        }
        long age = Build.VERSION.SDK_INT >= 17
            ? SystemClock.elapsedRealtime() - location.getElapsedRealtimeNanos() / 1_000_000
            : System.currentTimeMillis() - location.getTime();
        return age >= 0 && age <= FIX_MAX_AGE;
    }

    private void handleFixTimeout() {
        clearLocationRequest();
        message(R.string.mock_here_unavailable);
    }

    private void clearLocationRequest() {
        main.removeCallbacks(fixTimeout);
        if (fixListener == null) return;
        LocationListener listener = fixListener;
        fixListener = null;
        try { locationManager.removeUpdates(listener); }
        catch (SecurityException ignored) {}
    }

    void cancelPending() {
        lookupVersion++;
        clearLocationRequest();
    }

    private String placeLabel(String place) {
        return getString(HOME.equals(place) ? R.string.mock_home : R.string.mock_work);
    }

    private LocPoint getPlace(String place) {
        String point = places.getString(place, null);
        if (point != null) return parsePoint(point);
        if (places.contains(place)) return null;
        for (BookmarkItem bookmark : SharedPrefs.getBookmarkItems(this)) {
            if (bookmark != null && place.equalsIgnoreCase(bookmark.title) && bookmark.toPoint().isValid()) {
                return bookmark.toPoint();
            }
        }
        return null;
    }

    private void usePlace(String place, boolean start) {
        cancelPending();
        LocPoint point = getPlace(place);
        if (point == null) editPlace(place);
        else usePoint(point, placeLabel(place), start);
    }

    private void editPlace(String place) {
        cancelPending();
        EditText address = new EditText(this);
        address.setSingleLine();
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        address.setHint(R.string.mock_edit_place_hint);
        LocPoint previous = getPlace(place);
        LocPoint candidate = previous == null ? selection : previous;
        if (candidate != null) address.setText(candidate.toString());
        address.selectAll();
        AlertDialog editor = new AlertDialog.Builder(this).setTitle(getString(R.string.mock_edit_place, placeLabel(place)))
            .setView(address).setPositiveButton(R.string.mock_save, null)
            .setNeutralButton(R.string.mock_remove, (dialog, which) -> {
                cancelPending();
                places.edit().putString(place, "").commit();
            }).setNegativeButton(android.R.string.cancel, (dialog, which) -> cancelPending()).create();
        editor.setOnCancelListener(dialog -> cancelPending());
        editor.show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String query = address.getText().toString();
            editor.dismiss();
            lookUp(query, (point, label) -> {
                places.edit().putString(place, point.toString()).commit();
                message(getString(R.string.mock_saved, placeLabel(place)));
            });
        });
    }

    private interface PointAction { void use(LocPoint point, String label); }

    void importGoogleMap(String value) {
        if (GoogleMapLinks.inText(value) == null) {
            message(R.string.mock_google_invalid);
            return;
        }
        lookUp(value, (point, label) -> select(point, label, true));
    }

    private void lookUp(String value, PointAction action) {
        cancelPending();
        Uri googleLink = GoogleMapLinks.inText(value);
        if (googleLink == null) {
            resolve(value, action);
            return;
        }
        int version = lookupVersion;
        message(R.string.mock_searching);
        new Thread(() -> {
            try {
                Uri link = GoogleMapLinks.expand(googleLink);
                LocPoint point = GoogleMapLinks.coordinates(link);
                String address = point == null ? GoogleMapLinks.address(link) : null;
                main.post(() -> {
                    if (!visible || lookupVersion != version || isFinishing()) return;
                    if (point != null) action.use(point, null);
                    else if (address != null) resolve(address, action);
                    else message(R.string.mock_google_invalid);
                });
            } catch (IOException | RuntimeException error) {
                main.post(() -> {
                    if (visible && lookupVersion == version) message(R.string.mock_google_invalid);
                });
            }
        }, "GoogleMapLink").start();
    }

    private void resolve(String value, PointAction action) {
        String query = value.trim();
        LocPoint point = parsePoint(query);
        if (point != null) {
            action.use(point, null);
            return;
        }
        if (query.length() == 0 || query.matches(COORDINATE_PAIR)) {
            int error = query.length() == 0 ? R.string.mock_address_empty : R.string.mock_invalid_coords;
            message(error);
            return;
        }
        if (Build.VERSION.SDK_INT < 9 || !Geocoder.isPresent()) {
            message(R.string.mock_address_unavailable);
            return;
        }
        int version = lookupVersion;
        message(R.string.mock_searching);
        Geocoder geocoder = new Geocoder(getApplicationContext(), Locale.getDefault());
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                geocoder.getFromLocationName(query, 5, new Geocoder.GeocodeListener() {
                    @Override public void onGeocode(List<Address> addresses) {
                        main.post(() -> showAddresses(version, addresses, action));
                    }
                    @Override public void onError(String error) {
                        main.post(() -> showLookupError(version));
                    }
                });
            } catch (RuntimeException error) {
                showLookupError(version);
            }
        } else {
            new Thread(() -> {
                try {
                    List<Address> addresses = geocoder.getFromLocationName(query, 5);
                    main.post(() -> showAddresses(version, addresses, action));
                } catch (IOException | RuntimeException error) {
                    main.post(() -> showLookupError(version));
                }
            }, "AddressLookup").start();
        }
    }

    private void showLookupError(int version) {
        if (visible && lookupVersion == version) message(R.string.mock_address_unavailable);
    }

    private void showAddresses(int version, List<Address> results, PointAction action) {
        if (!visible || lookupVersion != version || isFinishing()) return;
        List<Address> safeResults = results == null ? Collections.emptyList() : results;
        ArrayList<LocPoint> points = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        for (Address address : safeResults) {
            if (!address.hasLatitude() || !address.hasLongitude()) continue;
            LocPoint point = new LocPoint(address.getLatitude(), address.getLongitude());
            if (!point.isValid()) continue;
            String label = address.getAddressLine(0);
            points.add(point);
            labels.add(label == null ? point.toString() : label);
        }
        if (points.isEmpty()) {
            message(R.string.mock_address_none);
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.mock_address_title)
            .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                if (visible && lookupVersion == version) action.use(points.get(index), labels.get(index));
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private LocPoint parsePoint(String value) {
        if (value == null) return null;
        try { return new LocPoint(value); }
        catch (NumberFormatException error) { return null; }
    }

    private void select(LocPoint point, String label, boolean focus) {
        selection = point;
        selectionLabel = label;
        String coordinates = point == null ? null
            : String.format(Locale.US, "%.5f, %.5f", point.getLatitude(), point.getLongitude());
        String name = label == null ? getString(R.string.mock_map_pin) : label;
        selectionTitle.setText(point == null ? getString(R.string.mock_map_pick) : name);
        selectionCaption.setText(point == null ? getString(R.string.mock_map_help) : coordinates);
        homeTitle.setText(point == null ? getString(R.string.mock_location_choose) : name);
        homeCaption.setText(point == null ? getString(R.string.mock_location_choose_hint) : coordinates);
        if (Build.VERSION.SDK_INT >= 19 && map != null && point != null) map.showPin(point, focus);
        refreshSession();
    }

    LocPoint selectedPoint() {
        return selection;
    }

    private void startAt(LocPoint point, String label) {
        select(point, label, false);
        if (!canMock()) {
            new AlertDialog.Builder(this).setTitle(R.string.mock_setup_title).setMessage(R.string.mock_setup_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.mock_open_settings, (dialog, which) -> {
                    try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
                    catch (ActivityNotFoundException error) { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
                }).show();
            return;
        }
        withLocationPermission(() -> {
            if (LocationService.isStarted()) {
                LocationService.getLocationThreadManager().jumpToLocation(point);
            } else {
                try {
                    LocationService.doStart(this, true, point, null, 0, selectedDelay());
                } catch (RuntimeException error) {
                    message(R.string.mock_provider_error);
                    return;
                }
            }
            SharedPrefs.putTripOrigin(this, point);
        });
    }

    private boolean canMock() {
        if (Build.VERSION.SDK_INT < 23) return true;
        AppOpsManager ops = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), getPackageName())
            == AppOpsManager.MODE_ALLOWED;
    }

    private void withLocationPermission(Runnable action) {
        if (RuntimePermissions.hasMandatoryPermissions(this)) {
            action.run();
            return;
        }
        permissionAction = action;
        ((AospMainActivity) getParent()).requestRuntimePermissions();
    }

    @Override
    public void doStart() {
        Runnable action = permissionAction;
        permissionAction = null;
        if (action != null) action.run();
    }

    void onPermissionDenied() {
        permissionAction = null;
        message(R.string.mock_location_permission);
    }

    private void message(int text) { message(getString(text)); }
    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
