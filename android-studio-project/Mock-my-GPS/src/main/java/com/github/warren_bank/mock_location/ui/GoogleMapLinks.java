package com.github.warren_bank.mock_location.ui;

import android.net.Uri;

import com.github.warren_bank.mock_location.data_model.LocPoint;
import com.github.warren_bank.mock_location.util.GeoPointParserUtil;
import com.github.warren_bank.mock_location.util.GeoPointParserUtil.GeoParsedPoint;

import java.io.IOException;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class GoogleMapLinks {
    private static final Pattern LINK = Pattern.compile("https://[^\\s<>\"]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACE_COORDINATES =
        Pattern.compile("!3d(-?\\d+(?:\\.\\d+)?)!4d(-?\\d+(?:\\.\\d+)?)");

    private GoogleMapLinks() {}

    static Uri inText(String text) {
        if (text == null) return null;
        Matcher links = LINK.matcher(text);
        while (links.find()) {
            Uri link = Uri.parse(links.group().replaceFirst("[).,;]+$", ""));
            if (isGoogleMap(link)) return link;
        }
        return null;
    }

    private static boolean isGoogleMap(Uri link) {
        String host = link.getHost();
        if (!"https".equalsIgnoreCase(link.getScheme()) || host == null) return false;
        String path = link.getPath();
        if (path == null || (link.getPort() != -1 && link.getPort() != 443)
            || link.getEncodedAuthority().indexOf('@') >= 0) return false;
        host = host.toLowerCase(Locale.US);
        if ("maps.app.goo.gl".equals(host) || ("goo.gl".equals(host) && path.startsWith("/maps/"))) return true;
        return (host.equals("maps.google.com") || host.equals("www.google.com") || host.equals("google.com"))
            && (path.startsWith("/maps") || host.equals("maps.google.com"));
    }

    static Uri expand(Uri link) throws IOException {
        // Follow only HTTPS redirects between recognized Google Maps endpoints.
        for (int count = 0; count < 4; count++) {
            String host = link.getHost();
            if (!"maps.app.goo.gl".equalsIgnoreCase(host) && !"goo.gl".equalsIgnoreCase(host)) return link;
            URL url = new URL(link.toString());
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(4000);
                connection.setReadTimeout(4000);
                int status = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (status < 300 || status >= 400 || location == null) break;
                Uri next = Uri.parse(new URL(url, location).toExternalForm());
                if (!isGoogleMap(next)) break;
                link = next;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Google Maps did not return a supported location");
    }

    static LocPoint coordinates(Uri link) {
        // A place pin can differ from the camera coordinates in Google Maps URLs.
        Matcher place = PLACE_COORDINATES.matcher(link.toString());
        if (place.find()) return point(place.group(1) + "," + place.group(2));
        for (String key : new String[]{"query", "q", "ll", "center"}) {
            LocPoint result = point(link.getQueryParameter(key));
            if (result != null) return result;
        }
        GeoParsedPoint parsed = GeoPointParserUtil.parse(link.toString());
        return parsed != null && parsed.isGeoPoint()
            ? point(parsed.getLatitude() + "," + parsed.getLongitude()) : null;
    }

    static String address(Uri link) {
        String query = link.getQueryParameter("query");
        if (query != null && query.trim().length() > 0) return query;
        query = link.getQueryParameter("q");
        if (query != null && query.trim().length() > 0) return query;
        GeoParsedPoint parsed = GeoPointParserUtil.parse(link.toString());
        return parsed != null && !parsed.isGeoPoint() ? parsed.getQuery() : null;
    }

    private static LocPoint point(String value) {
        if (value == null) return null;
        try { return new LocPoint(value); }
        catch (NumberFormatException error) { return null; }
    }
}
