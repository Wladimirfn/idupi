package com.idupi.app.ui.iducar

import java.util.Locale

/** One map position, WGS84 decimal degrees. */
internal data class IduCarMiniMapPoint(
    val latitude: Double,
    val longitude: Double,
)

/**
 * Builds the Leaflet/OpenStreetMap page and the small JavaScript commands the
 * Android side pushes into the map WebView. Pure strings and numbers only, so
 * the URL/JS shapes are covered by JVM tests.
 *
 * Why Leaflet: the map lives in one page for the whole trip; position updates
 * move the marker and recentre the existing map instance, so following the car
 * never reloads the page. The Waze iframe embed only accepts lat/lon in its URL,
 * so every move would be a reload.
 */
internal object IduCarMiniMapWeb {

    const val LEAFLET_VERSION = "1.9.4"
    const val LEAFLET_CSS = "https://unpkg.com/leaflet@$LEAFLET_VERSION/dist/leaflet.css"
    const val LEAFLET_JS = "https://unpkg.com/leaflet@$LEAFLET_VERSION/dist/leaflet.js"

    const val LIGHT_TILES = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    /**
     * Night look: the same OSM tiles, inverted and toned down. CARTO's dark
     * tiles now answer "API key required", so there is no free dark tile set.
     */
    const val NIGHT_TILE_FILTER = "invert(1) hue-rotate(180deg) brightness(0.95) contrast(0.85) saturate(0.7)"

    const val LIGHT_ATTRIBUTION = "&copy; colaboradores de OpenStreetMap"

    /** Virtual origin keeps the page on an HTTPS origin for the tile requests. */
    const val BASE_URL = "https://idupi.local/minimap"

    /**
     * R9g JavaScript bridge name. A plain Leaflet click (no drag) leaves the
     * focus mode; dragend/zoomend tell Android that the owner took the map
     * over, so follow and auto zoom pause.
     */
    const val BRIDGE_NAME = "IduCarMapBridge"

    /** Fallback view before the first fix (Santiago, where the owner drives). */
    const val DEFAULT_LATITUDE = -33.4489
    const val DEFAULT_LONGITUDE = -70.6693

    const val LIGHT_BACKGROUND = "#e2e8f0"
    const val DARK_BACKGROUND = "#0b1220"

    /** GTA-style route look; the night colour is the IDUPI accent. */
    const val ROUTE_DAY_COLOR = "#4F46E5"
    const val ROUTE_NIGHT_COLOR = "#6366F1"
    const val ROUTE_DAY_OUTLINE = "#ffffff"
    const val ROUTE_NIGHT_OUTLINE = "#0b1220"
    const val ROUTE_WEIGHT = 9
    const val ROUTE_OUTLINE_WEIGHT = 13
    /** Leaflet chokes on huge polylines in a WebView; keep the shape cheap. */
    const val ROUTE_MAX_POINTS = 400

    fun buildHtml(nightMode: Boolean, point: IduCarMiniMapPoint?): String {
        val start = if (IduCarMiniMapPolicy.isValidFix(point?.latitude, point?.longitude)) {
            point!!
        } else {
            IduCarMiniMapPoint(DEFAULT_LATITUDE, DEFAULT_LONGITUDE)
        }
        return HTML_TEMPLATE
            .replace("__NIGHT__", nightMode.toString())
            .replace("__LEAFLET_CSS__", LEAFLET_CSS)
            .replace("__LEAFLET_JS__", LEAFLET_JS)
            .replace("__LIGHT_TILES__", LIGHT_TILES)
            .replace("__NIGHT_FILTER__", NIGHT_TILE_FILTER)
            .replace("__LIGHT_ATTRIBUTION__", LIGHT_ATTRIBUTION)
            .replace("__LIGHT_BACKGROUND__", LIGHT_BACKGROUND)
            .replace("__DARK_BACKGROUND__", DARK_BACKGROUND)
            .replace("__BRIDGE_NAME__", BRIDGE_NAME)
            .replace("__ROUTE_DAY_COLOR__", ROUTE_DAY_COLOR)
            .replace("__ROUTE_NIGHT_COLOR__", ROUTE_NIGHT_COLOR)
            .replace("__ROUTE_DAY_OUTLINE__", ROUTE_DAY_OUTLINE)
            .replace("__ROUTE_NIGHT_OUTLINE__", ROUTE_NIGHT_OUTLINE)
            .replace("__ROUTE_WEIGHT__", ROUTE_WEIGHT.toString())
            .replace("__ROUTE_OUTLINE_WEIGHT__", ROUTE_OUTLINE_WEIGHT.toString())
            .replace("__LATITUDE__", formatCoordinate(start.latitude))
            .replace("__LONGITUDE__", formatCoordinate(start.longitude))
            .replace("__ZOOM__", IduCarMiniMapPolicy.DEFAULT_ZOOM.toString())
            .replace("__MAX_ZOOM__", IduCarMiniMapPolicy.MAX_ZOOM.toString())
    }

    /**
     * JavaScript that moves the marker, optionally turns the heading arrow and
     * recentres the map. [recenter] is false while the owner pans the focused
     * map, so a new fix does not yank the view back. [interactive] is the
     * gesture permission of the page: only the focused map lets touches reach
     * Leaflet.
     */
    fun positionJs(
        point: IduCarMiniMapPoint,
        headingDeg: Float?,
        interactive: Boolean,
        recenter: Boolean,
    ): String {
        if (!IduCarMiniMapPolicy.isValidFix(point.latitude, point.longitude)) return ""
        val heading = headingDeg
            ?.takeIf { it.isFinite() }
            ?.let { formatDecimal(IduCarMiniMapPolicy.normalizeDegrees(it)) }
            ?: "null"
        return "if(window.idupiMap){window.idupiMap.setPosition(" +
            formatCoordinate(point.latitude) + "," +
            formatCoordinate(point.longitude) + "," +
            heading + "," +
            interactive + "," +
            recenter + ");}"
    }

    fun interactionJs(interactive: Boolean): String =
        "if(window.idupiMap){window.idupiMap.setInteractive($interactive);}"

    /** Switches the map between the day tiles and the night filter. */
    fun nightJs(nightMode: Boolean): String =
        "if(window.idupiMap){window.idupiMap.setNight($nightMode);}"

    /** R9f: moves the page to a fixed zoom without any animation. */
    fun zoomJs(zoom: Int): String {
        val target = zoom.coerceIn(0, IduCarMiniMapPolicy.MAX_ZOOM)
        return "if(window.idupiMap){window.idupiMap.setZoom($target);}"
    }

    /**
     * R9g: centres the page on the car at [zoom] without animation. The recenter
     * control and the auto recenter while moving use this; the auto zoom uses
     * it too, so zooming in always brings the car to the middle of the map.
     */
    fun recenterJs(point: IduCarMiniMapPoint, zoom: Int): String {
        if (!IduCarMiniMapPolicy.isValidFix(point.latitude, point.longitude)) return ""
        val target = zoom.coerceIn(0, IduCarMiniMapPolicy.MAX_ZOOM)
        return "if(window.idupiMap){window.idupiMap.recenter(" +
            formatCoordinate(point.latitude) + "," +
            formatCoordinate(point.longitude) + "," +
            target + ");}"
    }

    /**
     * R9f: the focus mode resizes the WebView under Leaflet; ask it to measure
     * the new container once the animation settles.
     */
    fun invalidateSizeJs(): String =
        "if(window.idupiMap){window.idupiMap.invalidateSize();}"

    /**
     * Draws the GTA-style route: an outline under a thick accent line plus the
     * destination marker. Empty for no points; the page handles the fit.
     */
    fun routeJs(points: List<IduCarMiniMapPoint>): String {
        val simplified = simplifyRoute(points)
        if (simplified.size < 2) return ""
        val latlngs = simplified.joinToString(separator = ",") { point ->
            "[" + formatCoordinate(point.latitude) + "," +
                formatCoordinate(point.longitude) + "]"
        }
        return "if(window.idupiMap){window.idupiMap.setRoute([$latlngs]);}"
    }

    /** Removes the route and its destination marker from the page. */
    fun clearRouteJs(): String =
        "if(window.idupiMap){window.idupiMap.clearRoute();}"

    /**
     * Keeps every Nth point to bound the polyline, always keeping the first and
     * the last so the drawn route still starts at the car and ends at the
     * destination.
     */
    fun simplifyRoute(
        points: List<IduCarMiniMapPoint>,
        maxPoints: Int = ROUTE_MAX_POINTS,
    ): List<IduCarMiniMapPoint> {
        if (points.size <= maxPoints || maxPoints < 2) return points
        val step = kotlin.math.ceil(
            (points.size - 1).toDouble() / (maxPoints - 1).toDouble(),
        ).toInt().coerceAtLeast(1)
        val result = ArrayList<IduCarMiniMapPoint>(maxPoints)
        result.add(points.first())
        var index = step
        while (index < points.lastIndex) {
            result.add(points[index])
            index += step
        }
        result.add(points.last())
        return result
    }

    /** Locale-independent decimal: a comma here would break the JS call. */
    fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.6f", value)

    fun formatDecimal(value: Float): String = String.format(Locale.US, "%.1f", value)

    private val HTML_TEMPLATE = """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no"/>
<link rel="stylesheet" href="__LEAFLET_CSS__"/>
<style>
html, body, #map { margin:0; padding:0; height:100%; width:100%; background:__LIGHT_BACKGROUND__; }
.leaflet-container { font-family:sans-serif; }
.leaflet-control-attribution { font-size:9px; line-height:11px; max-width:100%; white-space:normal;
  background:rgba(2,6,23,0.55); color:#e2e8f0; padding:1px 4px; border-radius:4px; }
.leaflet-control-attribution a { color:#7dd3fc; }
body.night .leaflet-tile-pane { filter:__NIGHT_FILTER__; }
body.night, body.night #map, body.night .leaflet-container { background:__DARK_BACKGROUND__; }
.idupi-arrow { width:36px; height:36px; margin:-18px 0 0 -18px; }
.idupi-arrow svg { width:36px; height:36px; display:block; transform-origin:50% 50%;
  filter:drop-shadow(0 1px 2px rgba(0,0,0,0.65)); }
.idupi-dest { width:22px; height:30px; margin:-30px 0 0 -11px; }
.idupi-dest svg { width:22px; height:30px; display:block;
  filter:drop-shadow(0 1px 2px rgba(0,0,0,0.65)); }
</style>
</head>
<body>
<div id="map"></div>
<script src="__LEAFLET_JS__"></script>
<script>
(function () {
  var start = [__LATITUDE__, __LONGITUDE__];
  var zoom = __ZOOM__;
  var maxZoom = __MAX_ZOOM__;
  var night = __NIGHT__;
  // R9g: Leaflet fires move/zoom events for programmatic changes too. The
  // flag keeps those from being reported as an owner interaction.
  var applying = false;
  // R8: no continuous map animation on a car display. Leaflet's zoom, fade
  // and marker transitions would redraw the tile pane for every frame.
  var map = L.map('map', {
    zoomControl: false,
    attributionControl: true,
    dragging: false,
    touchZoom: false,
    doubleClickZoom: false,
    scrollWheelZoom: false,
    boxZoom: false,
    keyboard: false,
    zoomAnimation: false,
    fadeAnimation: false,
    markerZoomAnimation: false
  });
  map.setView(start, zoom);
  map.attributionControl.setPrefix(false);

  var tiles = L.tileLayer('__LIGHT_TILES__', {
    maxZoom: maxZoom,
    detectRetina: true,
    attribution: '__LIGHT_ATTRIBUTION__'
  });
  tiles.on('tileerror', function (e) {
    console.warn('tileerror ' + (e && e.tile ? e.tile.src : ''));
  });
  tiles.addTo(map);

  function applyStyle() {
    document.body.classList.toggle('night', night);
    document.body.style.background = night ? '__DARK_BACKGROUND__' : '__LIGHT_BACKGROUND__';
  }
  applyStyle();

  var arrow = '<svg viewBox="0 0 24 24"><path d="M12 1.5 L21 21.5 L12 16.8 L3 21.5 Z" ' +
    'fill="#38bdf8" stroke="#0f172a" stroke-width="1.1" stroke-linejoin="round"/></svg>';
  var icon = L.divIcon({
    className: 'idupi-arrow',
    html: arrow,
    iconSize: [36, 36],
    iconAnchor: [18, 18]
  });
  var marker = L.marker(start, { icon: icon, interactive: false, keyboard: false }).addTo(map);

  var destPin = '<svg viewBox="0 0 22 30"><path d="M11 1 C5.5 1 1 5.5 1 11 C1 18 11 29 11 29 C11 29 21 18 21 11 C21 5.5 16.5 1 11 1 Z" ' +
    'fill="__ROUTE_NIGHT_COLOR__" stroke="__ROUTE_NIGHT_OUTLINE__" stroke-width="1.4"/><circle cx="11" cy="11" r="3.6" fill="#ffffff"/></svg>';
  var destIcon = L.divIcon({
    className: 'idupi-dest',
    html: destPin,
    iconSize: [22, 30],
    iconAnchor: [11, 30]
  });
  var routeOutline = null;
  var routeLine = null;
  var destinationMarker = null;

  function routeColors() {
    return {
      line: night ? '__ROUTE_NIGHT_COLOR__' : '__ROUTE_DAY_COLOR__',
      outline: night ? '__ROUTE_NIGHT_OUTLINE__' : '__ROUTE_DAY_OUTLINE__'
    };
  }

  function clearRoute() {
    if (routeOutline) { map.removeLayer(routeOutline); routeOutline = null; }
    if (routeLine) { map.removeLayer(routeLine); routeLine = null; }
    if (destinationMarker) { map.removeLayer(destinationMarker); destinationMarker = null; }
  }

  function setRoute(latlngs) {
    clearRoute();
    if (!latlngs || latlngs.length < 2) { return; }
    var colors = routeColors();
    routeOutline = L.polyline(latlngs, {
      color: colors.outline,
      weight: __ROUTE_OUTLINE_WEIGHT__,
      opacity: 0.9,
      lineCap: 'round',
      lineJoin: 'round',
      interactive: false
    }).addTo(map);
    routeLine = L.polyline(latlngs, {
      color: colors.line,
      weight: __ROUTE_WEIGHT__,
      opacity: 1,
      lineCap: 'round',
      lineJoin: 'round',
      interactive: false
    }).addTo(map);
    destinationMarker = L.marker(latlngs[latlngs.length - 1], {
      icon: destIcon,
      interactive: false,
      keyboard: false
    }).addTo(map);
    // Fit once, when the route arrives. Keep that overview zoom for the trip
    // so following the car shows the big GTA line instead of jumping back in.
    applying = true;
    try {
      map.fitBounds(L.latLngBounds(latlngs), { padding: [22, 22], animate: false });
      zoom = map.getZoom();
    } finally {
      applying = false;
    }
  }

  function setInteractive(value) {
    var interactive = !!value;
    map.dragging[interactive ? 'enable' : 'disable']();
    map.touchZoom[interactive ? 'enable' : 'disable']();
    map.doubleClickZoom[interactive ? 'enable' : 'disable']();
    map.scrollWheelZoom[interactive ? 'enable' : 'disable']();
    map.boxZoom[interactive ? 'enable' : 'disable']();
  }

  function setPosition(lat, lon, heading, allowGestures, recenter) {
    if (!isFinite(lat) || !isFinite(lon)) { return; }
    var point = [lat, lon];
    marker.setLatLng(point);
    if (recenter) {
      // R9g: follow uses the app's own zoom (the overview, the route fit or
      // the driving zoom), so a position push keeps the car centred there.
      applying = true;
      try {
        map.setView(point, zoom, { animate: false });
      } finally {
        applying = false;
      }
    }
    if (heading !== null && isFinite(heading)) {
      var element = marker.getElement();
      var svg = element ? element.querySelector('svg') : null;
      if (svg) { svg.style.transform = 'rotate(' + heading + 'deg)'; }
    }
    setInteractive(!!allowGestures);
  }

  function setNight(value) {
    night = !!value;
    applyStyle();
    if (routeOutline && routeLine) {
      var colors = routeColors();
      routeOutline.setStyle({ color: colors.outline });
      routeLine.setStyle({ color: colors.line });
    }
  }

  function setZoom(value) {
    var target = Number(value);
    if (!isFinite(target)) { return; }
    zoom = Math.max(0, Math.min(maxZoom, Math.round(target)));
    applying = true;
    try {
      map.setView(map.getCenter(), zoom, { animate: false });
    } finally {
      applying = false;
    }
  }

  // R9g: puts the car back in the middle at the requested zoom. Used by the
  // recenter control and by the auto recenter while moving.
  function recenter(lat, lon, targetZoom) {
    if (!isFinite(lat) || !isFinite(lon)) { return; }
    var target = Number(targetZoom);
    zoom = isFinite(target)
      ? Math.max(0, Math.min(maxZoom, Math.round(target)))
      : map.getZoom();
    applying = true;
    try {
      map.setView([lat, lon], zoom, { animate: false });
    } finally {
      applying = false;
    }
  }

  function invalidateSize() {
    map.invalidateSize({ animate: false });
  }

  // R9g: a plain click (Leaflet suppresses it after a drag) leaves focus
  // mode. A drag or a pinch tells Android to pause follow and auto zoom.
  function notifyBridge(method) {
    try {
      var bridge = window.__BRIDGE_NAME__;
      if (bridge && typeof bridge[method] === 'function') { bridge[method](); }
    } catch (e) {
      console.warn('bridge ' + method + ' failed');
    }
  }
  map.on('click', function () { notifyBridge('onTap'); });
  map.on('dragend', function () {
    if (!applying) { notifyBridge('onInteraction'); }
  });
  map.on('zoomend', function () {
    zoom = map.getZoom();
    if (!applying) { notifyBridge('onInteraction'); }
  });

  setInteractive(false);
  window.idupiMap = {
    setPosition: setPosition,
    setInteractive: setInteractive,
    setNight: setNight,
    setZoom: setZoom,
    recenter: recenter,
    invalidateSize: invalidateSize,
    setRoute: setRoute,
    clearRoute: clearRoute
  };
})();
</script>
</body>
</html>
    """.trimIndent()
}
