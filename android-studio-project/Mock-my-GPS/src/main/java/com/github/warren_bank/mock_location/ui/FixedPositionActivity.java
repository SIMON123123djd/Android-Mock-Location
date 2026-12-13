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
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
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
    private EditText input;
    private Button submit;
    private Button timer;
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
        input = (EditText) findViewById(R.id.input_fixed_position);
        submit = (Button) findViewById(R.id.button_toggle_state);
        timer = (Button) findViewById(R.id.button_mock_timer);
        if (Build.VERSION.SDK_INT >= 14) {
            for (int id : new int[]{R.id.button_toggle_state, R.id.button_mock_timer, R.id.button_voice,
                R.id.button_here, R.id.button_home, R.id.button_work, R.id.button_edit_places}) {
                ((Button) findViewById(id)).setAllCaps(false);
            }
        }
        places = getSharedPreferences("quick_places", MODE_PRIVATE);
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (state != null) {
            input.setText(state.getString("location"));
            if (state.containsKey("nextDelay")) nextDelay = state.getLong("nextDelay");
        } else if (LocationService.isStarted()) {
            LocPoint point = LocationService.getLocationThreadManager().getCurrentLocPoint();
            if (point != null) input.setText(point.toString());
        } else if (SharedPrefs.hasTripOrigin(this)) {
            LocPoint point = SharedPrefs.getTripOrigin(this);
            if (point.isValid()) input.setText(point.toString());
        }

        submit.setOnClickListener(v -> submitLocation());
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            submitLocation();
            return true;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) { cancelPending(); }
        });
        findViewById(R.id.button_voice).setOnClickListener(v -> listen());
        findViewById(R.id.button_here).setOnClickListener(v -> keepHere());
        findViewById(R.id.button_home).setOnClickListener(v -> usePlace(HOME));
        findViewById(R.id.button_work).setOnClickListener(v -> usePlace(WORK));
        findViewById(R.id.button_edit_places).setOnClickListener(v ->
            new AlertDialog.Builder(this).setTitle(R.string.mock_edit_places)
                .setItems(new String[]{placeLabel(HOME), placeLabel(WORK)},
                    (dialog, index) -> editPlace(index == 0 ? HOME : WORK)).show());
        timer.setOnClickListener(v -> chooseTimer());
        refreshSession();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("location", input.getText().toString());
        state.putLong("nextDelay", nextDelay);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        refreshSession();
    }

    @Override
    protected void onPause() {
        visible = false;
        cancelPending();
        super.onPause();
    }

    void refreshSession() {
        boolean active = LocationService.isStarted();
        long delay = selectedDelay();
        if (active) delay = LocationService.getLocationThreadManager().getStopDelay();
        String action = getString(active ? R.string.mock_update : R.string.mock_start);
        if (!action.contentEquals(submit.getText())) submit.setText(action);
        String timing = getString(R.string.mock_timer_value, delay == 0
            ? getString(R.string.mock_timer_off) : minutesLabel(delay));
        if (!timing.contentEquals(timer.getText())) timer.setText(timing);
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
            keepHere();
        } else if (command.equals(HOME) || command.equals("go home")) {
            usePlace(HOME);
        } else if (command.equals(WORK) || command.equals("go to work")) {
            usePlace(WORK);
        } else {
            input.setText(phrase.replaceFirst("(?i)^(?:set (?:my )?location to|take me to)\\s+", ""));
            submitLocation();
        }
    }

    private void submitLocation() {
        resolve(input.getText().toString(), this::startAt, input);
    }

    private void keepHere() {
        cancelPending();
        if (LocationService.isStarted()) {
            LocationThreadManager manager = LocationService.getLocationThreadManager();
            LocPoint current = manager.getCurrentLocPoint();
            if (current != null) {
                manager.keepHere();
                select(current);
                SharedPrefs.putTripOrigin(this, current);
                return;
            }
        }
        withLocationPermission(this::findDeviceLocation);
    }

    private void findDeviceLocation() {
        cancelPending();
        if (LocationService.isStarted()) {
            keepHere();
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
                startAt(new LocPoint(newest.getLatitude(), newest.getLongitude()));
                return;
            }
            fixListener = new LocationListener() {
                @Override public void onLocationChanged(Location location) {
                    if (fixListener != this || !isUsableFix(location)) return;
                    clearLocationRequest();
                    if (LocationService.isStarted()) keepHere();
                    else startAt(new LocPoint(location.getLatitude(), location.getLongitude()));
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

    private void usePlace(String place) {
        cancelPending();
        LocPoint point = getPlace(place);
        if (point == null) editPlace(place);
        else startAt(point);
    }

    private void editPlace(String place) {
        cancelPending();
        EditText address = new EditText(this);
        address.setSingleLine();
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        address.setHint(R.string.mock_edit_place_hint);
        LocPoint previous = getPlace(place);
        address.setText(previous == null ? input.getText() : previous.toString());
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
            resolve(query, point -> {
                places.edit().putString(place, point.toString()).commit();
                message(getString(R.string.mock_saved, placeLabel(place)));
            }, null);
        });
    }

    private interface PointAction { void use(LocPoint point); }

    private void resolve(String value, PointAction action, EditText field) {
        cancelPending();
        String query = value.trim();
        LocPoint point = parsePoint(query);
        if (point != null) {
            action.use(point);
            return;
        }
        if (query.length() == 0 || query.matches(COORDINATE_PAIR)) {
            int error = query.length() == 0 ? R.string.mock_address_empty : R.string.mock_invalid_coords;
            if (field != null) field.setError(getString(error));
            else message(error);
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
                if (visible && lookupVersion == version) action.use(points.get(index));
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private LocPoint parsePoint(String value) {
        try { return new LocPoint(value); }
        catch (NumberFormatException error) { return null; }
    }

    private void select(LocPoint point) {
        input.setText(point.toString());
        input.setSelection(input.length());
    }

    private void startAt(LocPoint point) {
        select(point);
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
