package com.github.warren_bank.mock_location.ui.components;

import android.annotation.TargetApi;
import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.IOException;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.github.warren_bank.mock_location.data_model.LocPoint;

@TargetApi(19)
public final class StreetMapView extends WebView {
    private static final String MAP_ORIGIN = "https://appassets.androidplatform.net/pin-map/";
    private static final String PAGE = MAP_ORIGIN + "index.html";
    private static final String ATTRIBUTION = "https://www.openstreetmap.org/copyright";
    private LocPoint current;
    private boolean loaded;
    private Listener listener;

    public interface Listener {
        void onPinSelected(LocPoint point);
        void onAttributionRequested();
    }

    public StreetMapView(Context context) {
        super(context);
    }

    public void open(Listener listener) {
        this.listener = listener;
        // Only the packaged map runs scripts. Tile images load directly from OpenStreetMap.
        getSettings().setJavaScriptEnabled(true);
        getSettings().setAllowFileAccess(false);
        getSettings().setAllowContentAccess(false);
        getSettings().setAllowFileAccessFromFileURLs(false);
        getSettings().setAllowUniversalAccessFromFileURLs(false);
        getSettings().setUserAgentString(getSettings().getUserAgentString()
            + " Mock-my-GPS/2.5 (+https://github.com/SIMON123123djd/Android-Mock-Location)");
        setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return serveAsset(url);
            }

            @TargetApi(21)
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return serveAsset(request.getUrl().toString());
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNavigation(Uri.parse(url));
            }

            @TargetApi(24)
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.isForMainFrame() || handleNavigation(request.getUrl());
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (!PAGE.equals(url)) return;
                loaded = true;
                if (current != null) showPin(current, true);
            }
        });
        loadUrl(PAGE);
    }

    private WebResourceResponse serveAsset(String url) {
        if (!url.startsWith(MAP_ORIGIN)) return null;
        String file = url.substring(MAP_ORIGIN.length());
        String type;
        switch (file) {
            case "index.html": type = "text/html"; break;
            case "map.js":
            case "leaflet.js": type = "text/javascript"; break;
            case "leaflet.css":
            case "map.css": type = "text/css"; break;
            default: return null;
        }
        try {
            return new WebResourceResponse(type, "UTF-8", getContext().getAssets().open("pin-map/" + file));
        } catch (IOException error) {
            return null;
        }
    }

    private boolean handleNavigation(Uri uri) {
        if ("mockpin".equals(uri.getScheme()) && "selection".equals(uri.getHost())) {
            String lat = uri.getQueryParameter("lat");
            String lon = uri.getQueryParameter("lon");
            if (lat != null && lon != null && listener != null) {
                try {
                    current = new LocPoint(lat + "," + lon);
                    listener.onPinSelected(current);
                } catch (NumberFormatException ignored) {}
            }
        } else if (ATTRIBUTION.equals(uri.toString()) && listener != null) {
            listener.onAttributionRequested();
        }
        return !PAGE.equals(uri.toString());
    }

    public void showPin(LocPoint point, boolean focus) {
        current = point;
        if (!loaded || current == null) return;
        evaluateJavascript("window.pinMap && window.pinMap.show(" + point.getLatitude()
            + "," + point.getLongitude() + "," + focus + ")", null);
    }

    public void zoom(boolean closer) {
        if (loaded) evaluateJavascript("window.pinMap && window.pinMap.zoom(" + (closer ? 1 : -1) + ")", null);
    }

    public void refreshSize() {
        if (loaded) evaluateJavascript("window.pinMap && window.pinMap.resize()", null);
    }
}
