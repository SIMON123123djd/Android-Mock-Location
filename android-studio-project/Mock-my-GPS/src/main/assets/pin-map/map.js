(() => {
  "use strict";
  const map = L.map("map", {
    zoomControl: false,
    maxZoom: 19,
    minZoom: 2,
    worldCopyJump: true
  }).setView([20, 0], 2);
  map.attributionControl.setPrefix(false);
  const tiles = L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
    updateWhenIdle: true,
    keepBuffer: 1
  }).addTo(map);

  const notice = document.getElementById("offline");
  let failed = 0;
  tiles.on("loading", () => { failed = 0; });
  tiles.on("tileerror", () => { failed += 1; if (failed >= 3) notice.hidden = false; });
  tiles.on("tileload", () => { notice.hidden = true; });

  const icon = L.divIcon({
    className: "selection-pin",
    html: '<span class="pin-shape" aria-hidden="true"></span>',
    iconSize: [25, 32],
    iconAnchor: [12, 30]
  });
  let marker;

  function report(point) {
    // The host handles only this navigation and validates both coordinates.
    const latitude = Math.max(-90, Math.min(90, point.lat));
    const longitude = map.wrapLatLng(point).lng;
    window.location.href = "mockpin://selection?lat=" + latitude + "&lon=" + longitude;
  }

  function place(point) {
    if (marker) {
      marker.setLatLng(point);
    } else {
      marker = L.marker(point, { icon, title: "Selected location", draggable: true }).addTo(map);
      marker.on("dragend", () => report(marker.getLatLng()));
    }
  }

  map.on("click", event => {
    place(event.latlng);
    report(event.latlng);
  });

  window.pinMap = {
    show(latitude, longitude, focus) {
      const point = L.latLng(latitude, longitude);
      place(point);
      if (focus) map.setView(point, Math.max(16, map.getZoom()), { animate: false });
    },
    zoom(delta) {
      map.setZoom(map.getZoom() + delta);
    },
    resize() {
      map.invalidateSize({ pan: false });
    }
  };
})();
