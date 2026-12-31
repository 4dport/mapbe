import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.FeatureMerge;
import com.onthegomap.planetiler.Planetiler;
import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.config.Arguments;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmRelationInfo;
import com.onthegomap.planetiler.reader.osm.OsmReader;
import com.onthegomap.planetiler.reader.WithTags;
import com.onthegomap.planetiler.geo.GeometryException;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Coordinate;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import javax.print.DocFlavor.STRING;

public class RailwayRoutes implements Profile {
  /*
   * Information retained from each OSM route relation.
   */
  private record RouteInfo(
      @Override long id,
      String route,
      String long_name,
      String short_name,
      String ref,
      String network,
      String operator,
      String colour,
      String from,
      String to,
      String service
  ) implements OsmRelationInfo {}
  private static Integer parseSpeedKmh(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      String normalized = value.trim().toLowerCase();
      double multiplier = 1.0;
      if (normalized.endsWith("mph")) {
        multiplier = 1.609344;
        normalized = normalized.replace("mph", "").trim();
      } else if (normalized.endsWith("knots") || normalized.endsWith("knot") || normalized.endsWith("kn")) {
        multiplier = 1.852;
        normalized = normalized.replaceAll("knots|knot|kn", "").trim();
      } else {
        normalized = normalized.replace("km/h", "").replace("kph", "").trim();
      }
      double speed = Double.parseDouble(normalized);
      return speed > 0 ? (int)Math.round(speed * multiplier) : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }
  private final ConcurrentMap<Long, Integer> wayMaxspeeds = new ConcurrentHashMap<>();
  
  @Override
  public void preprocessOsmWay(OsmElement.Way way) {
      Integer speed = parseSpeedKmh(way.getString("maxspeed"));
      if (speed != null) {
          wayMaxspeeds.put(way.id(), speed);
      }
  }
  /*
   * Map OSM route values to output layer names.
   */
  private static String getRouteLayer(String route) {
    return switch (route) {
      case "tram","subway","light_rail","monorail" -> "rail_route_urban";
      case "train","railway" -> "rail_route_long";
      // case "tram"      -> "rail_tram";
      // case "subway"    -> "rail_subway";
      // case "light_rail"-> "rail_light_rail";
      // case "monorail"  -> "rail_monorail";
      // case "train"     -> "rail_train";
      // case "railway"   -> "rail_railway";
      default          -> null;
    };
  }
  private static int getRouteMinZoom(String route) {
    return switch (route) {
      case "train", "railway" -> 4;
      case "subway", "light_rail", "monorail" -> 9;
      case "tram" -> 10;
      default -> 10;
    };
  }
  /*
   * Safely retrieve an OSM tag as a string.
   */
  private static String tag(SourceFeature feature, String key) {
    Object value = feature.tags().get(key);
    return value == null ? null : value.toString();
  }

  private static void addAttr(
      FeatureCollector.Feature output,
      String key,
      String value
  ) {
    if (value != null && !value.isBlank()) {
      output.setAttr(key, value);
    }
  }

  /*
   * PASS 1: Collect route relation information.
   */
  @Override
  public List<OsmRelationInfo> preprocessOsmRelation(OsmElement.Relation relation) {
    if (!"route".equals(relation.getTag("type"))) {
      return null;
    }
    String route = relation.getString("route");
    if (!List.of("tram","subway","light_rail","monorail","train","railway","construction").contains(route)) {
      return null;
    }
    String service = relation.getString("service");
    // Your existing route metadata
    String names[] = qrDispName(relation);
    RouteInfo info = new RouteInfo(
        relation.id(),
        route,
        names[1],
        names[0],
        relation.getString("ref"),
        relation.getString("network"),
        relation.getString("operator"),
        relation.getString("colour"),
        relation.getString("from"),
        relation.getString("to"),
        service
    );
    // Keep your original route processing, and additionally mark qualifying long-distance routes.
    // List<OsmRelationInfo> result = new ArrayList<>();
    // result.add(info);
    // if (!List.of("tram","subway","light_rail","monorail").contains(route)) {//"train".equals(route) || "railway".equals(route)
    //   result.add(new LongDistanceRouteInfo(relation.id(), route, service));
    // }
    return List.of(info);
  }

  /*
   * PASS 2: Emit member ways into their respective route layers.
   *
   * A way can belong to multiple route relations.
   * Each relation produces a separate route feature.
   */
  @Override
  public void processFeature(SourceFeature sourceFeature, FeatureCollector features) {
    if (sourceFeature.canBeLine()) {
      for (var member : sourceFeature.relationInfo(RouteInfo.class, true)) {
        RouteInfo route = member.relation();
        String layer = getRouteLayer(route.route());
        if (layer == null) {
          continue;
        }
        int minZoom = getRouteMinZoom(route.route());
        FeatureCollector.Feature output = features.line(layer)
            .setZoomRange(minZoom, 14).setMinPixelSize(0);
        // Original relation identity
        output.setAttr("route_id", route.id());
        output.setAttr("route", route.route());
        // Route metadata
        addAttr(output, "name", route.long_name());
        if (layer.contains("urban")){
          addAttr(output, "short_name", route.short_name());
          addAttr(output, "colour", route.colour());
        }
        addAttr(output, "ref", route.ref());
        addAttr(output, "network", route.network());
        addAttr(output, "operator", route.operator());
        addAttr(output, "from", route.from());
        addAttr(output, "to", route.to());
        addAttr(output, "service", route.service());
        // OSM relation member role
        addAttr(output, "role", member.role());
        // output.setAttr("is_high_speed", route.highSpeed());
        // if (route.maxTrackSpeedKmh() != null) {
        //   output.setAttr("max_track_speed_kmh", route.maxTrackSpeedKmh());
        // }
        // output.setAttr("speed_tagged_way_count", route.speedTaggedWayCount());
        // output.setAttr("high_speed_way_count", route.highSpeedWayCount());
      }
      // 上為路綫，下為軌道實體
      String railway = sourceFeature.getString("railway");
      boolean isRailConstructing = "construction".equals(railway) && ("rail".equals(sourceFeature.getString("construction")) || "rail".equals(sourceFeature.getString("construction:railway")));
      if ("rail".equals(railway) || isRailConstructing) {
        List<OsmReader.RelationMember<RouteInfo>> routes = sourceFeature.relationInfo(RouteInfo.class);
        List<OsmReader.RelationMember<RouteInfo>> longDistanceRoutes = routes.stream().filter(member -> {
          RouteInfo route = member.relation();
          return !List.of("tram","subway","light_rail","monorail").contains(route.route()); //"train".equals(route.route()) && ("long_distance".equals(route.service()) || "high_speed".equals(route.service()));
        }).toList();
        if (!longDistanceRoutes.isEmpty()) {
          var track = features.line("rail_track");
          String names[] = qrDispName(sourceFeature);
          track.setZoomRange(4, 14).setMinPixelSize(0);
          track.setAttr("railway", railway);
          track.setAttr("name", names[1]);
          track.setAttr("用途", sourceFeature.getString("usage"));
          track.setAttr("服務", sourceFeature.getString("service"));
          track.setAttr("最高速", parseSpeedKmh(sourceFeature.getString("maxspeed")));
          // track.setAttr("供电方式", sourceFeature.getString("electrified"));
          // track.setAttr("电壓", sourceFeature.getString("voltage"));
          // track.setAttr("頻率", sourceFeature.getString("frequency"));
          // track.setAttr("軌距", sourceFeature.getString("gauge"));
          String isHighspeed = sourceFeature.getString("highspeed");
          if (isHighspeed != null) {
            track.setAttr("高速", isHighspeed.equals("yes"));
          }
          track.setAttr("路綫數", longDistanceRoutes.size());
          track.setAttr("在建", isRailConstructing);
          String isBridge = sourceFeature.getString("bridge"), isTunnel = sourceFeature.getString("tunnel");
          if (isBridge != null && !isBridge.equals("no")) {
            track.setAttr("橋隧", "橋");
            track.setAttr("layer", sourceFeature.getString("layer"));
          } else if (isTunnel != null && !isTunnel.equals("no")) {
            track.setAttr("橋隧", "隧");
            track.setAttr("layer", sourceFeature.getString("layer"));
          }
        }
      }
    }
    // Also extract independently mapped railway stations and stops.
    processStationOrStop(sourceFeature, features);
  }
  /**
   * Station and stop classification.
   *
   * These features are extracted from their own OSM tags, not from route relation membership.
   */
  private static String classifyStation(SourceFeature feature) {
    boolean subway = "subway".equals(tag(feature, "station")) ||
        "yes".equals(tag(feature, "subway"));
    boolean lightRail = "light_rail".equals(tag(feature, "station")) ||
        "yes".equals(tag(feature, "light_rail"));
    boolean tram = "yes".equals(tag(feature, "tram"));
    boolean monorail = "yes".equals(tag(feature, "monorail"));
    boolean urban = subway || lightRail || tram || monorail;
    boolean train = "yes".equals(tag(feature, "train"));
    String urclass = "";
    if (subway) {
        urclass = "重";
    } else if (lightRail) {
        urclass = "輕";
    } else if (monorail) {
        urclass = "單";
    } else if (tram) {
        urclass = "面";
    }
    if (urban && train) {
        return "混";
    }
    if (urban) {
        return "邑" + urclass;
    }
    // train=yes alone does not establish long-distance service.
    return "長";
  }

  private static boolean isRailTagged(SourceFeature feature) {
    return feature.hasTag("train", "yes") || feature.hasTag("railway", "yes") ||
        feature.hasTag("subway", "yes") ||
        feature.hasTag("tram", "yes") ||
        feature.hasTag("light_rail", "yes") ||
        feature.hasTag("monorail", "yes");
  }

  private static boolean isStation(SourceFeature feature) {
    return feature.hasTag("railway", "station", "halt") ||
        (feature.hasTag("public_transport", "station") &&
            (feature.hasTag("railway", "station") ||
                isRailTagged(feature)));
  }

  private static boolean isStop(SourceFeature feature) {
    return feature.hasTag("railway", "tram_stop", "stop") ||
        (feature.hasTag("public_transport", "stop_position") &&
            isRailTagged(feature));
  }
  private void processStationOrStop(SourceFeature feature, FeatureCollector features) {
    String layer = null;
    if (isStation(feature)) {
        char classification = classifyStation(feature).charAt(0);
        layer = switch (classification) {
            case '邑', '混' -> "rail_station_urban";
            // case '混' -> "rail_station_mixed";
            default -> "rail_station_long";
        };
    } else if (isStop(feature)) {
        layer = "rail_stop";
    }
    if (layer == null) {
        return;
    }
    int minZoom = 9;
    if (layer.equals("rail_station_urban")) {
        minZoom = 10;
    } else if (layer.equals("rail_stop")) {
        minZoom = 14;
    }
    if (feature.isPoint()) {
        FeatureCollector.Feature output = features.point(layer).setZoomRange(minZoom, 14);
        addStationAttributes(output, feature);
    }
    if (feature.canBePolygon() && isStation(feature)) {
        FeatureCollector.Feature output = features.polygon(layer+"_polygon").setZoomRange(13, 14);
        addStationAttributes(output, feature);
        Geometry polygon;
        try{polygon = feature.worldGeometry();} catch(Exception e){return;}
        if (polygon != null && !polygon.isEmpty()) {
            Geometry point = polygon.getInteriorPoint();
            var outputPoint = features.geometry(layer, point).setZoomRange(minZoom, 14).setMinPixelSize(0);
            addStationAttributes(outputPoint, feature);
        }
    }
  }
  private static final 轉字 charCCP = new 轉字(), charJP = new 轉字(), charTR = new 轉字();
  public RailwayRoutes() {
    try {
      charCCP.loadGeoMapping(Path.of("data","據坐標轉字表.tsv")); charCCP.loadRegexMapping(Path.of("data","詞表.tsv")); charCCP.loadMapping(Path.of("data","Characters.tsv")); charCCP.loadMapping(Path.of("data","CharactersJP.tsv")); charCCP.loadMapping(Path.of("data","Char1m.tsv"));
      charJP.loadGeoMapping(Path.of("data","據坐標轉字表.tsv")); charJP.loadRegexMapping(Path.of("data","詞表.tsv")); charJP.loadMapping(Path.of("data","CharactersJP.tsv")); charJP.loadMapping(Path.of("data","Characters.tsv")); charJP.loadMapping(Path.of("data","Char1m.tsv"));
      charTR.loadMapping(Path.of("data","Finetunes.tsv"));
    } catch (Exception e) {
      throw new RuntimeException("无法加載映射", e);
    }
  }
  private static final String[][] namesChangeSgp = {{"EWL","東西"},{"NSL","南北"},{"NEL","東北"},{"CCL","環"},{"DTL","市區"},{"TEL","湯東"},{"JRL","裕廊"},{"SKLRT","盛港輕軌"},{"PGLRT","榜鵝輕軌"},{"BPLRT","武吉班讓輕軌"},{"Sentosa Express","聖淘沙"},{"Skytrain","航廈"}};
  private static final String[][] namesChange香港 = {{"TCL","東涌"},{"ISL","港島"},{"KTL","觀塘"},{"TML","屯馬"},{"TWL","荃灣"},{"DRL","迪士尼"},{"AEL","機場"},{"WRL","西鐵"},{"URL","市區"},{"TKL","將軍澳"},{"EAL","東鐵"}};
  private static final String[][] namesChange澳門 = {{"Taipa","氹仔"},{"Seac Pai Van","石排灣"},{"Hengqin","橫琴"}};
  private static final String[][] namesChange北京 = {{"L1","首都機場"},{"24;L2","亦莊"},{"25N","房山"},{"25S","燕房"}};
  private static final String[][] namesChange重慶 = {{"BT","璧銅"},{"JT","江跳"},{"环","環"}};
  private static final String[][] namesChange天津 = {{"津静线","津靜"}};
  private static final String[][] namesChange廣州 = {{"GF","廣佛"},{"APM","自動"}};
  private static final String[][] namesChange臺北 = {{"R","淡水信義"},{"G","松山新店"},{"BL","板南"},{"O","中和新蘆"},{"Y","環"},{"BR","文湖"},{"V","淡海"}};
  private static final String[][] namesChange東京 = {{"Y","有樂町"},{"M","丸之內"},{"C","千代田"},{"H","日比谷"},{"G","銀座"},{"Z","半藏門"},{"F","副都心"},{"T","東西"},{"N","南北"},{"A","淺草"},{"I","三田"},{"S","新宿"},{"E","大江戶"},{"Al","機場特快"},{"R","臨海"},{"U","百合鷗"},{"TS","天空樹"},{"JL","常磐"},{"JJ","常磐"},{"KS-AE","空港淺草特快"},{"TR","東葉"},{"MO","單軌羽田"},{"OH","小田原"},{"TJ","東上"}};
  private static final String[][] namesChangeClr = {{"Red","赤"},{"Green","綠"},{"Blue","藍"},{"Brown","棕"},{"Yellow","黃"},{"Orange","橙"}};
  private static final String[][] namesChangeKL = {{"SP","大城堡"}};
  private static final String[][] namesChangeJKT = {{"M","南北"},{"TB","東西"},{"LRT","輕軌"}};
  private static final String[][] 據起訖地轉字 = {{"丰台","丰","豐"},{"沈阳","沈","瀋"}};
  private static String translateLine(String ref, String[][] nameMap, WithTags feature){
    for (var cname : nameMap)
      if (ref.equals(cname[0])){
        ref = cname[1];
        System.out.println(feature.getString("from")+"->"+feature.getString("to")+"："+ cname[0] +"===>"+ cname[1]);
      }
    return ref;
  }
  private static String[] qrDispName(WithTags feature) {
    String fullName = "", shortName;
    String[] outName = 擇名器.擇名(feature.tags());
    if (outName[0] != null){
      fullName = outName[1];
      if (feature instanceof SourceFeature spatialFeature) {
        try {
          Geometry geometry = spatialFeature.latLonGeometry();
          Coordinate coord = geometry.getCoordinates()[0];
          fullName = charCCP.geoConvert(fullName, coord.x, coord.y);
          // if (coord.x < 116.5 && coord.x > 116 && coord.y < 39.9 && coord.y > 39.7)
          //   fullName = fullName.replace("丰台", "豐臺").replace("丰", "豐");
          // if (coord.x < 134.9 && coord.x > 115.5 && coord.y < 53.6 && coord.y > 38.5)
          //   fullName = fullName.replaceAll("沈(?![丘家氏村莊屯])", "瀋");
          } catch (GeometryException e) {}
      }
      if (outName[0].endsWith(":ja")) {
        fullName = charJP.convertRegex(fullName);
        fullName = charJP.convert(fullName);
      } else if (outName[0].endsWith(":zh-Hans") || outName[0].endsWith(":zh") || outName[0].equals("name")) {
        fullName = charCCP.convertRegex(fullName);
        fullName = charCCP.convert(fullName);
      } else {
        // fullName = outName[1];
      }
      fullName = charTR.convert(fullName);
      // 非對稱繁簡字地名。因數據源之繁體中文字段亦有誤，故不能依賴之
      String fromPlace = feature.getString("from") != null ? feature.getString("from") : "";
      String toPlace = feature.getString("to") != null ? feature.getString("to") : "";
      for (var cname : 據起訖地轉字)
        if (fromPlace.contains(cname[0]) || toPlace.contains(cname[0]))
          fullName = fullName.replace(cname[1], cname[2]);
    }
    String ref = feature.getString("ref");
    if (ref == null || ref.isBlank()) {
      shortName = "";
    } else {
      ref = ref.trim();
      if (ref.matches("[0-9]+")) {
        shortName = ref + (feature.hasTag("route","tram") ? "路" : "號綫");
      } else if (ref.matches(".+[綫線线]")) {
        shortName = ref.substring(0, ref.length() - 1) + "綫";
      } else {
        //     if (coord.x < 104.0832 && coord.x > 103.6061 && coord.y < 1.4786 && coord.y > 1.2377)
        //       System.out.println(ref + "在新加坡！");
        String netw = feature.getString("network");if (netw ==null) netw = "";
        String oprt = feature.getString("operator");if (oprt ==null) oprt = "";
        if (netw.equals("Mass Rapid Transit") || netw.contains("Singapore") || netw.contains("Sentosa") || oprt.contains("Changi")){
          ref = translateLine(ref, namesChangeSgp, feature);
        } else if (oprt.contains("香港")){
          ref = translateLine(ref, namesChange香港, feature);
        } else if (netw.contains("澳門")) {
          ref = translateLine(ref, namesChange澳門, feature);
        } else if (netw.contains("北京") || oprt.contains("北京")) {
          ref = translateLine(ref, namesChange北京, feature);
        } else if (netw.contains("重庆") || oprt.contains("重庆")) {
          ref = translateLine(ref, namesChange重慶, feature);
        } else if (netw.contains("天津") || oprt.contains("天津")) {
          ref = translateLine(ref, namesChange天津, feature);
        } else if (netw.contains("广州") || oprt.contains("广州")) {
          ref = translateLine(ref, namesChange廣州, feature);
        } else if (netw.contains("臺北") || oprt.contains("臺北")|| netw.contains("新北") || oprt.contains("新北")) {
          ref = translateLine(ref, namesChange臺北, feature);
        } else if (netw.contains("東京") || netw.contains("都営") || oprt.contains("東京") || oprt.contains("東葉高速")) {
          ref = translateLine(ref, namesChange東京, feature);
        } else if (netw.equals("Rapid KL")) {
          ref = translateLine(ref, namesChangeKL, feature);
        } else if (netw.contains("Jakarta")) {
          ref = translateLine(ref, namesChangeJKT, feature);
        } else {
          ref = translateLine(ref, namesChangeClr, feature);
        }
        shortName = ref + "綫";
      }
    }
    return new String[]{shortName, fullName};
  }
  private static void addStationAttributes(FeatureCollector.Feature output, SourceFeature feature) {
    String names[] = qrDispName(feature);
    addAttr(output, "name", names[1]);
    addAttr(output, "ref", tag(feature, "ref"));
    addAttr(output, "operator", tag(feature, "operator"));
    addAttr(output, "network", tag(feature, "network"));
    addAttr(output, "railway", tag(feature, "railway"));
    addAttr(output, "station", tag(feature, "station"));
    addAttr(output, "public_transport", tag(feature, "public_transport"));
    String stationClass = classifyStation(feature);
    if (stationClass.length() > 1){
      stationClass = stationClass.substring(1, 2);
    }
    addAttr(output,"class", stationClass);
  }

  /*
   * Merge connected member ways belonging to the same route.
   * route_id is retained, so different services remain separate.
   */
  @Override
  public List<VectorTile.Feature> postProcessLayerFeatures(
      String layer, int zoom, List<VectorTile.Feature> items
  ) {
    if (layer.startsWith("rail_") &&
        !layer.equals("rail_station_urban") && !layer.equals("rail_station_long") &&
        !layer.equals("rail_stop")) {
      return FeatureMerge.mergeLineStrings(items, 0.5, 0.1, 4);
    }
    return items;
  }

  @Override
  public String name() {
    return "開放街圖之鐵路";
  }
  @Override
  public String description() {
    return "長短途鐵路和車站、停靠點";
  }
  @Override
  public String attribution() {
    return "<a href=\"https://www.openstreetmap.org/\" target=\"_blank\">&copy; 開放街圖之貢獻者</a>";//Profile.OSM_ATTRIBUTION
  }
  @Override
  public boolean isOverlay() {
    return true;
  }

  /*
   * Main entry point.
   */
  public static void main(String[] args) throws Exception {
    Arguments arguments = Arguments.fromArgsOrConfigFile(args);
    Planetiler.create(arguments).setProfile(new RailwayRoutes())
        .addOsmSource("osm",
            Path.of("data/鐵路.osm.pbf")//"data/sources/route.osm.pbf"
        ).overwriteOutput(Path.of("鐵路.pmtiles"))
        .run();
  }
}
