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
    const val DARK_TILES = "https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png"

    const val LIGHT_ATTRIBUTION = "&copy; colaboradores de OpenStreetMap"
    const val DARK_ATTRIBUTION = "&copy; colaboradores de OpenStreetMap &copy; CARTO"

    /** Virtual origin keeps the page on an HTTPS origin for the tile requests. */
    const val BASE_URL = "https://idupi.local/minimap"

    /** Fallback view before the first fix (Santiago, where the owner drives). */
    const val DEFAULT_LATITUDE = -33.4489
    const val DEFAULT_LONGITUDE = -70.6693

    const val LIGHT_BACKGROUND = "#e2e8f0"
    const val DARK_BACKGROUND = "#0b1220"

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
            .replace("__DARK_TILES__", DARK_TILES)
            .replace("__LIGHT_ATTRIBUTION__", LIGHT_ATTRIBUTION)
            .replace("__DARK_ATTRIBUTION__", DARK_ATTRIBUTION)
            .replace("__LIGHT_BACKGROUND__", LIGHT_BACKGROUND)
            .replace("__DARK_BACKGROUND__", DARK_BACKGROUND)
            .replace("__LATITUDE__", formatCoordinate(start.latitude))
            .replace("__LONGITUDE__", formatCoordinate(start.longitude))
            .replace("__ZOOM__", IduCarMiniMapPolicy.DEFAULT_ZOOM.toString())
            .replace("__MAX_ZOOM__", IduCarMiniMapPolicy.MAX_ZOOM.toString())
    }

    /**
     * JavaScript that moves the marker, optionally turns the heading arrow and
     * recentres the map. [recenter] is false while the owner pans the map at a
     * standstill, so a new fix does not yank the view back.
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

    /** Swaps the tile layer between the light OSM style and the dark CARTO one. */
    fun nightJs(nightMode: Boolean): String =
        "if(window.idupiMap){window.idupiMap.setNight($nightMode);}"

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
.idupi-arrow { width:36px; height:36px; margin:-18px 0 0 -18px; }
.idupi-arrow svg { width:36px; height:36px; display:block; transform-origin:50% 50%;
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
  var styles = {
    light: { url: '__LIGHT_TILES__', attr: '__LIGHT_ATTRIBUTION__', bg: '__LIGHT_BACKGROUND__' },
    dark: { url: '__DARK_TILES__', attr: '__DARK_ATTRIBUTION__', bg: '__DARK_BACKGROUND__' }
  };
  var map = L.map('map', {
    zoomControl: false,
    attributionControl: true,
    dragging: false,
    touchZoom: false,
    doubleClickZoom: false,
    scrollWheelZoom: false,
    boxZoom: false,
    keyboard: false
  });
  map.setView(start, zoom);
  map.attributionControl.setPrefix(false);
  var tiles = null;

  function applyStyle() {
    var style = night ? styles.dark : styles.light;
    document.body.style.background = style.bg;
    if (tiles) { map.removeLayer(tiles); }
    tiles = L.tileLayer(style.url, {
      maxZoom: maxZoom,
      subdomains: 'abcd',
      detectRetina: true,
      attribution: style.attr
    }).addTo(map);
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
      map.setView(point, Math.max(map.getZoom(), zoom), { animate: false });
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
  }

  setInteractive(false);
  window.idupiMap = {
    setPosition: setPosition,
    setInteractive: setInteractive,
    setNight: setNight
  };
})();
</script>
</body>
</html>
    """.trimIndent()
}
