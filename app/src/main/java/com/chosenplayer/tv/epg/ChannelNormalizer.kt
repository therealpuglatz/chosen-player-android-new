package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.EpgProgram
import java.text.Normalizer
import java.util.Locale

object ChannelNormalizer {
    private val prefixRegex = Regex(
        "^(?:[A-Z]{2,3}|UK|US|USA|IL|ISR|DE|GER|FR|FRA|ES|ESP|IT|ITA|NL|NED|BE|BEL|PT|POR|TR|TUR|AR|ARB|MENA|CA|CAN|AU|AUS|PL|POL|RO|ROM|RU|RUS|GR|GRE|SE|NO|DK|FI|BR|MX|ARG|HR|RS|CH|AT|IE|IN|ZA|CZ|HU|SK|BG|UA|BEIN|VIP|RAW|HEVC|UHD|FHD|HD|SD|4K|8K)\\s*[|:_\\-/•·]+\\s*",
        RegexOption.IGNORE_CASE
    )
    private val qualityRegex = Regex(
        "\\b(?:8k|4k|uhd|fhd|full\\s*hd|ultra\\s*hd|hd|sd|hevc|h\\.?265|h\\.?264|3840p|2160p|1440p|1080p|720p|576p|480p|25fps|30fps|50fps|60fps|hdr10|hdr|dolby|atmos|raw|vip|backup|bak|bkup|low|hq|lq|ppv|live|stream|feed|tv\\s*hd|multi|sub|dub)\\b",
        RegexOption.IGNORE_CASE
    )
    private val bracketRegex = Regex("\\[[^\\]]*]|\\([^)]*\\)")
    private val punctRegex = Regex("[^\\p{L}\\p{Nd}\\s]+")
    private val spacesRegex = Regex("\\s+")
    private val numRegex = Regex("\\b(\\d+)\\b")
    private val trailingCountryRegex = Regex(
        "\\s+(?:il|isr|uk|gb|eng|us|usa|de|ger|es|esp|fr|fra|it|ita|nl|ned|be|bel|pt|por|pl|pol|tr|tur|ar|arb|mena|ca|can|au|aus|za|gr|gre|ro|rom|se|swe|no|nor|dk|den|fi|fin|br|bra|mx|mex|arg|hr|cro|rs|srb|ch|sui|at|aut|ie|ire|in|ind|cz|cze|hu|sk|bg|ua|ru|eu|int|latam|east|west)$",
        RegexOption.IGNORE_CASE
    )
    private val globalCarrierPrefixRegex = Regex(
        "^(?:yes|hot|sting|cellcom|partner|free\\s*tv|freetv|virgin(?:\\s+media)?|freesat|freeview|osn|dstv|sfr|orange|bouygues|kpn|vodafone|digiturk|d\\s*smart|tivibu|magenta|telekom|bell|rogers|shaw|telus|directv|dish|xfinity|spectrum|foxtel|claro|vivo|meo|nos|nowo|telenet|proximus|swisscom|sunrise|maxtv|a1|mts|sbb|cyfra|nc\\s+plus|tatasky|tata\\s+play|airtel|astro|m\\s+plus)\\s+",
        RegexOption.IGNORE_CASE
    )
    private val placeholderTitleRegex = Regex(
        "^(?:time\\s*shift(?:\\s+for\\s+time)?|timeshift(?:\\s+for\\s+time)?|catch\\s*up|catchup|archive|no\\s*(?:info|information|epg|data|guide|program|programme|signal|title|description|event|broadcast)|tba|tbd|n/?a|unknown|empty|test|offline|coming\\s*soon|placeholder|channel\\s*\\d+|live\\s*\\d+|program\\s*\\d+|אין\\s*מידע|אין\\s*נתונים|ללא\\s*מידע|אין\\s*תוכנית|לא\\s*זמין)(?:\\s*[-:#.]?\\s*\\d{0,4})?$",
        RegexOption.IGNORE_CASE
    )
    private val dynamicNetRegex = Regex(
        "^(bein sports?|dazn|arena sport|sport klub|sport tv|eleven sports?|cosmote sport|novasports?|polsat sport|digi sport|ziggo sport|ssc|ad sports|tsn|fox sports?|espn|tnt sports?|bt sport|canal plus sport|rmc sport|tivibu spor|s sport|premier sports?|v sport|supersport|eurosport|rai|npo|france|orf|srf|rtl|mbc|tvp|sky sport bundesliga|sky sports?)\\s*(?:hd|max|xtra|extra|premier|english|arabic|fr|es|tr|us|au|de|it|nl|pl|pt|uk)?\\s*(\\d{1,2})$",
        RegexOption.IGNORE_CASE
    )

    private val sportsKeywords = listOf(
        "sport", "espn", "bein", "sky sport", "tnt sport", "bt sport", "dazn", "eurosport",
        "fox sport", "nba", "nfl", "mlb", "nhl", "ufc", "ppv", "f1", "formula", "premier league",
        "champions", "movistar", "canal+ sport", "eleven", "setanta", "viaplay", "supersport",
        "tsn", "sportsnet", "golf", "tennis", "boxing", "cricket", "one hd", "5sport", "5live",
        "5plus", "5gold", "5stars", "ספורט", "צ'רלטון"
    )

    private val countryPrefixMap = mapOf(
        "IL" to "IL", "ISR" to "IL", "ISRAEL" to "IL",
        "UK" to "UK", "GB" to "UK", "ENG" to "UK",
        "US" to "US", "USA" to "US",
        "DE" to "DE", "GER" to "DE",
        "FR" to "FR", "FRA" to "FR",
        "ES" to "ES", "ESP" to "ES",
        "IT" to "IT", "ITA" to "IT",
        "NL" to "NL", "NED" to "NL",
        "BE" to "BE", "BEL" to "BE",
        "PT" to "PT", "POR" to "PT",
        "TR" to "TR", "TUR" to "TR",
        "PL" to "PL", "POL" to "PL",
        "GR" to "GR", "GRE" to "GR",
        "RO" to "RO", "ROM" to "RO",
        "SE" to "SE", "SWE" to "SE",
        "NO" to "NO", "NOR" to "NO",
        "DK" to "DK", "DEN" to "DK",
        "FI" to "FI", "FIN" to "FI",
        "CA" to "CA", "CAN" to "CA",
        "AU" to "AU", "AUS" to "AU",
        "ZA" to "ZA", "BR" to "BR", "BRA" to "BR",
        "MX" to "MX", "MEX" to "MX", "ARG" to "ARG",
        "HR" to "HR", "CRO" to "HR", "RS" to "RS", "SRB" to "RS",
        "CH" to "CH", "SUI" to "CH", "AT" to "AT", "AUT" to "AT",
        "IE" to "IE", "IRE" to "IE", "IN" to "IN", "IND" to "IN",
        "AR" to "AR", "ARB" to "AR", "MENA" to "AR", "AE" to "AR", "UAE" to "AR", "SA" to "AR", "QA" to "AR", "EG" to "AR", "BEIN" to "AR"
    )

    private val canonicalAliases = mapOf(
        // ==================== ISRAEL (IL) ====================
        "ספורט 1" to "il_sport_1", "sport 1 il" to "il_sport_1", "sport1 il" to "il_sport_1", "charlton 1" to "il_sport_1", "charlton sport 1" to "il_sport_1", "yes sport 1" to "il_sport_1", "hot sport 1" to "il_sport_1",
        "ספורט 2" to "il_sport_2", "sport 2 il" to "il_sport_2", "sport2 il" to "il_sport_2", "charlton 2" to "il_sport_2", "charlton sport 2" to "il_sport_2", "yes sport 2" to "il_sport_2", "hot sport 2" to "il_sport_2",
        "ספורט 3" to "il_sport_3", "sport 3 il" to "il_sport_3", "sport3 il" to "il_sport_3", "charlton 3" to "il_sport_3", "charlton sport 3" to "il_sport_3", "yes sport 3" to "il_sport_3", "hot sport 3" to "il_sport_3",
        "ספורט 4" to "il_sport_4", "sport 4 il" to "il_sport_4", "sport4 il" to "il_sport_4", "charlton 4" to "il_sport_4", "charlton sport 4" to "il_sport_4", "yes sport 4" to "il_sport_4", "hot sport 4" to "il_sport_4",
        "ספורט 5" to "il_sport_5", "5sport" to "il_sport_5", "5 sport" to "il_sport_5", "sport 5" to "il_sport_5", "sport5" to "il_sport_5", "sport 5 il" to "il_sport_5", "yes sport 5" to "il_sport_5", "hot sport 5" to "il_sport_5", "yes sport 5 max" to "il_sport_5", "sport 5 max" to "il_sport_5", "5sport max" to "il_sport_5",
        "ספורט 5 פלוס" to "il_sport_5plus", "5 פלוס" to "il_sport_5plus", "5plus" to "il_sport_5plus", "5 plus" to "il_sport_5plus", "sport 5 plus" to "il_sport_5plus", "yes sport 5 plus" to "il_sport_5plus", "hot sport 5 plus" to "il_sport_5plus",
        "ספורט 5 לייב" to "il_sport_5live", "5 לייב" to "il_sport_5live", "5live" to "il_sport_5live", "5 live" to "il_sport_5live", "sport 5 live" to "il_sport_5live", "yes sport 5 live" to "il_sport_5live", "hot sport 5 live" to "il_sport_5live",
        "ספורט 5 גולד" to "il_sport_5gold", "5 גולד" to "il_sport_5gold", "5gold" to "il_sport_5gold", "5 gold" to "il_sport_5gold", "sport 5 gold" to "il_sport_5gold", "yes sport 5 gold" to "il_sport_5gold", "hot sport 5 gold" to "il_sport_5gold",
        "ספורט 5 סטארס" to "il_sport_5stars", "5 סטארס" to "il_sport_5stars", "5stars" to "il_sport_5stars", "5 stars" to "il_sport_5stars", "sport 5 stars" to "il_sport_5stars", "yes sport 5 stars" to "il_sport_5stars", "hot sport 5 stars" to "il_sport_5stars",
        "וואן" to "il_one_1", "one il" to "il_one_1", "one 1" to "il_one_1", "one sport" to "il_one_1", "yes one" to "il_one_1", "yes one 1" to "il_one_1", "hot one" to "il_one_1",
        "וואן 2" to "il_one_2", "one 2" to "il_one_2", "one2" to "il_one_2", "yes one 2" to "il_one_2", "hot one 2" to "il_one_2",
        "one doco" to "il_one_doco", "one docu" to "il_one_doco", "yes one doco" to "il_one_doco", "וואן דוקו" to "il_one_doco",
        "כאן 11" to "il_kan_11", "kan 11" to "il_kan_11", "kan11" to "il_kan_11", "channel 11 il" to "il_kan_11", "ערוץ 11" to "il_kan_11", "yes 11" to "il_kan_11", "hot 11" to "il_kan_11", "11 il" to "il_kan_11",
        "קשת 12" to "il_keshet_12", "keshet 12" to "il_keshet_12", "keshet12" to "il_keshet_12", "channel 12" to "il_keshet_12", "channel 12 il" to "il_keshet_12", "ערוץ 12" to "il_keshet_12", "yes 12" to "il_keshet_12", "hot 12" to "il_keshet_12", "12 il" to "il_keshet_12",
        "רשת 13" to "il_reshet_13", "reshet 13" to "il_reshet_13", "reshet13" to "il_reshet_13", "channel 13" to "il_reshet_13", "channel 13 il" to "il_reshet_13", "ערוץ 13" to "il_reshet_13", "yes 13" to "il_reshet_13", "hot 13" to "il_reshet_13", "13 il" to "il_reshet_13",
        "עכשיו 14" to "il_now_14", "now 14" to "il_now_14", "channel 14" to "il_now_14", "channel 14 il" to "il_now_14", "ערוץ 14" to "il_now_14", "yes 14" to "il_now_14", "hot 14" to "il_now_14", "14 il" to "il_now_14",
        "ערוץ 9" to "il_ch_9", "channel 9 il" to "il_ch_9", "israel plus" to "il_ch_9", "yes 9" to "il_ch_9", "hot 9" to "il_ch_9", "9 il" to "il_ch_9",
        "ערוץ 10" to "il_ch_10", "channel 10 il" to "il_ch_10", "ערוץ הכלכלה" to "il_ch_10", "yes 10" to "il_ch_10", "hot 10" to "il_ch_10", "10 il" to "il_ch_10",
        "כאן חינוכית" to "il_kan_23", "חינוכית 23" to "il_kan_23", "kan educational" to "il_kan_23", "kan hinuchit" to "il_kan_23", "hinuchit 23" to "il_kan_23", "channel 23 il" to "il_kan_23", "yes 23" to "il_kan_23", "hot 23" to "il_kan_23", "23 il" to "il_kan_23",
        "ערוץ 24" to "il_ch_24", "channel 24 il" to "il_ch_24", "music 24" to "il_ch_24", "מוזיקה 24" to "il_ch_24", "yes 24" to "il_ch_24", "hot 24" to "il_ch_24", "24 il" to "il_ch_24",
        "מכאן 33" to "il_makan_33", "makan 33" to "il_makan_33", "makan" to "il_makan_33", "yes 33" to "il_makan_33", "33 il" to "il_makan_33",
        "ערוץ 98" to "il_ch_98", "channel 98 il" to "il_ch_98", "yes 98" to "il_ch_98", "hot 98" to "il_ch_98", "98 il" to "il_ch_98",
        "ערוץ הכנסת" to "il_knesset_99", "knesset" to "il_knesset_99", "knesset channel" to "il_knesset_99", "channel 99 il" to "il_knesset_99", "yes 99" to "il_knesset_99", "hot 99" to "il_knesset_99", "99 il" to "il_knesset_99",
        "הלא tv" to "il_hala_tv", "הלא" to "il_hala_tv", "hala tv" to "il_hala_tv", "hala" to "il_hala_tv", "yes hala" to "il_hala_tv", "hot hala" to "il_hala_tv",
        "ערוץ 8" to "il_hot_8", "hot 8" to "il_hot_8", "hot8" to "il_hot_8", "yes 8" to "il_hot_8", "8 il" to "il_hot_8",
        "i24news" to "il_i24news", "i24 news" to "il_i24news", "i24news hebrew" to "il_i24news", "i24news english" to "il_i24news",
        "yes tv drama" to "il_yes_drama", "yes drama" to "il_yes_drama", "יס דרמה" to "il_yes_drama",
        "yes tv comedy" to "il_yes_comedy", "yes comedy" to "il_yes_comedy", "יס קומדי" to "il_yes_comedy",
        "yes tv action" to "il_yes_action", "yes action" to "il_yes_action", "יס אקשן" to "il_yes_action",
        "yes movies drama" to "il_yes_movies_drama", "יס מוביז דרמה" to "il_yes_movies_drama",
        "yes movies action" to "il_yes_movies_action", "יס מוביז אקשן" to "il_yes_movies_action",
        "yes movies comedy" to "il_yes_movies_comedy", "יס מוביז קומדי" to "il_yes_movies_comedy",
        "yes movies kids" to "il_yes_movies_kids", "יס מוביז קידס" to "il_yes_movies_kids",
        "yes docu" to "il_yes_docu", "yes doco" to "il_yes_docu", "יס דוקו" to "il_yes_docu",
        "yes israeli" to "il_yes_israeli", "יס קולנוע ישראלי" to "il_yes_israeli", "קולנוע ישראלי" to "il_yes_israeli",
        "hot 3" to "il_hot_3", "הוט 3" to "il_hot_3", "hot zone" to "il_hot_zone", "הוט זון" to "il_hot_zone",
        "hot comedy" to "il_hot_comedy", "הוט קומדי" to "il_hot_comedy", "hot hbo" to "il_hot_hbo", "הוט hbo" to "il_hot_hbo",
        "hot cinema 1" to "il_hot_cinema_1", "הוט סינמה 1" to "il_hot_cinema_1",
        "hot cinema 2" to "il_hot_cinema_2", "הוט סינמה 2" to "il_hot_cinema_2",
        "hot cinema 3" to "il_hot_cinema_3", "הוט סינמה 3" to "il_hot_cinema_3",
        "hot cinema 4" to "il_hot_cinema_4", "הוט סינמה 4" to "il_hot_cinema_4",

        // ==================== UK & IRELAND ====================
        "bbc 1" to "uk_bbc1", "bbc one" to "uk_bbc1", "bbc one london" to "uk_bbc1",
        "bbc 2" to "uk_bbc2", "bbc two" to "uk_bbc2",
        "bbc 3" to "uk_bbc3", "bbc three" to "uk_bbc3",
        "bbc 4" to "uk_bbc4", "bbc four" to "uk_bbc4",
        "bbc news" to "uk_bbcnews", "bbc world news" to "uk_bbcnews",
        "itv" to "uk_itv1", "itv 1" to "uk_itv1", "itv1" to "uk_itv1",
        "itv 2" to "uk_itv2", "itv2" to "uk_itv2", "itv 3" to "uk_itv3", "itv3" to "uk_itv3", "itv 4" to "uk_itv4", "itv4" to "uk_itv4",
        "channel 4" to "uk_ch4", "ch 4 uk" to "uk_ch4", "channel 5" to "uk_ch5", "ch 5 uk" to "uk_ch5",
        "e4" to "uk_e4", "film 4" to "uk_film4", "film4" to "uk_film4", "more 4" to "uk_more4", "more4" to "uk_more4",
        "sky atlantic" to "uk_sky_atlantic", "sky max" to "uk_sky_max", "sky showcase" to "uk_sky_showcase",
        "sky witness" to "uk_sky_witness", "sky crime" to "uk_sky_crime", "sky news" to "uk_sky_news",
        "sky documentaries" to "uk_sky_docs", "sky docs" to "uk_sky_docs", "sky nature" to "uk_sky_nature", "sky history" to "uk_sky_history",
        "sky cinema premiere" to "uk_sky_premiere", "sky premiere" to "uk_sky_premiere",
        "sky cinema hits" to "uk_sky_hits", "sky hits" to "uk_sky_hits",
        "sky cinema greats" to "uk_sky_greats", "sky greats" to "uk_sky_greats",
        "sky cinema action" to "uk_sky_action", "sky cinema comedy" to "uk_sky_comedy",
        "sky cinema thriller" to "uk_sky_thriller", "sky cinema drama" to "uk_sky_drama", "sky cinema family" to "uk_sky_family",
        "bt sport 1" to "uk_tnt_sports_1", "tnt sports 1" to "uk_tnt_sports_1", "tnt sport 1" to "uk_tnt_sports_1",
        "bt sport 2" to "uk_tnt_sports_2", "tnt sports 2" to "uk_tnt_sports_2", "tnt sport 2" to "uk_tnt_sports_2",
        "bt sport 3" to "uk_tnt_sports_3", "tnt sports 3" to "uk_tnt_sports_3", "tnt sport 3" to "uk_tnt_sports_3",
        "bt sport 4" to "uk_tnt_sports_4", "tnt sports 4" to "uk_tnt_sports_4", "tnt sport 4" to "uk_tnt_sports_4",
        "bt sport ultimate" to "uk_tnt_ultimate", "tnt sports ultimate" to "uk_tnt_ultimate",
        "sky sports main event" to "uk_sky_sports_main", "sky sport main event" to "uk_sky_sports_main",
        "sky sports premier league" to "uk_sky_sports_pl", "sky sports pl" to "uk_sky_sports_pl",
        "sky sports football" to "uk_sky_sports_football", "sky sports f1" to "uk_sky_sports_f1",
        "sky sports cricket" to "uk_sky_sports_cricket", "sky sports golf" to "uk_sky_sports_golf",
        "sky sports tennis" to "uk_sky_sports_tennis", "sky sports action" to "uk_sky_sports_action",
        "sky sports arena" to "uk_sky_sports_arena", "sky sports mix" to "uk_sky_sports_mix",
        "sky sports news" to "uk_sky_sports_news", "sky sports plus" to "uk_sky_sports_plus",
        "premier sports 1" to "uk_prem_1", "viaplay sports 1" to "uk_prem_1",
        "premier sports 2" to "uk_prem_2", "viaplay sports 2" to "uk_prem_2",
        "rte 1" to "ie_rte1", "rte one" to "ie_rte1", "rte 2" to "ie_rte2", "rte two" to "ie_rte2",

        // ==================== USA, CANADA & GLOBAL ====================
        "espn" to "us_espn", "espn 1" to "us_espn", "espn usa" to "us_espn",
        "espn 2" to "us_espn2", "espn2" to "us_espn2", "espn u" to "us_espnu", "espnu" to "us_espnu",
        "espn news" to "us_espnnews", "espnews" to "us_espnnews", "espn deportes" to "us_espndeportes",
        "fs1" to "us_fs1", "fox sports 1" to "us_fs1", "fox sport 1" to "us_fs1",
        "fs2" to "us_fs2", "fox sports 2" to "us_fs2", "fox sport 2" to "us_fs2",
        "cbs sports network" to "us_cbssn", "cbssn" to "us_cbssn",
        "nfl network" to "us_nflnet", "nfl redzone" to "us_nflrz", "nfl red zone" to "us_nflrz",
        "nba tv" to "us_nbatv", "nbatv" to "us_nbatv", "mlb network" to "us_mlbnet", "nhl network" to "us_nhlnet",
        "tennis channel" to "us_tennis", "golf channel" to "us_golf",
        "cnn" to "us_cnn", "cnn international" to "us_cnni", "cnni" to "us_cnni",
        "fox news" to "us_foxnews", "fox news channel" to "us_foxnews", "msnbc" to "us_msnbc", "cnbc" to "us_cnbc",
        "hbo" to "us_hbo", "hbo 1" to "us_hbo", "hbo east" to "us_hbo", "hbo 2" to "us_hbo2", "hbo2" to "us_hbo2",
        "showtime" to "us_showtime", "starz" to "us_starz", "cinemax" to "us_cinemax",
        "amc" to "us_amc", "fx" to "us_fx", "fxx" to "us_fxx", "tnt" to "us_tnt", "tbs" to "us_tbs",
        "usa network" to "us_usanet", "syfy" to "us_syfy", "sci fi" to "us_syfy",
        "a and e" to "us_ae", "bravo" to "us_bravo", "lifetime" to "us_lifetime", "hallmark channel" to "us_hallmark",
        "history" to "global_history", "history channel" to "global_history", "the history channel" to "global_history",
        "discovery" to "global_discovery", "discovery channel" to "global_discovery",
        "nat geo" to "global_natgeo", "national geographic" to "global_natgeo", "national geographic channel" to "global_natgeo",
        "nat geo wild" to "global_natgeowild", "national geographic wild" to "global_natgeowild",
        "animal planet" to "global_animalplanet", "tlc" to "global_tlc", "hgtv" to "global_hgtv", "food network" to "global_foodnet",
        "cartoon network" to "global_cn", "nickelodeon" to "global_nick", "nick jr" to "global_nickjr",
        "disney channel" to "global_disney", "disney junior" to "global_disneyjr", "disney jr" to "global_disneyjr",
        "comedy central" to "global_comedy", "mtv" to "global_mtv", "paramount network" to "global_paramount",
        "eurosport 1" to "eu_eurosport1", "euro sport 1" to "eu_eurosport1",
        "eurosport 2" to "eu_eurosport2", "euro sport 2" to "eu_eurosport2",

        // ==================== EUROPE, MENA, ZA, AU ====================
        "ard" to "de_daserste", "das erste" to "de_daserste", "ard das erste" to "de_daserste",
        "zdf" to "de_zdf", "rtl" to "de_rtl", "rtl television" to "de_rtl", "rtl 2" to "de_rtl2", "rtl zwei" to "de_rtl2", "rtl2" to "de_rtl2",
        "sat 1" to "de_sat1", "sat1" to "de_sat1", "prosieben" to "de_pro7", "pro 7" to "de_pro7", "pro7" to "de_pro7",
        "kabel eins" to "de_kabel1", "kabel 1" to "de_kabel1", "vox" to "de_vox", "3sat" to "de_3sat", "arte" to "de_arte",
        "sky sport bundesliga 1" to "de_skybuli1", "sky sport bundesliga" to "de_skybuli1", "sky sport top event" to "de_skytop",
        "tf1" to "fr_tf1", "tf 1" to "fr_tf1", "france 2" to "fr_fr2", "france 3" to "fr_fr3", "france 4" to "fr_fr4", "france 5" to "fr_fr5",
        "m6" to "fr_m6", "m 6" to "fr_m6", "bfm tv" to "fr_bfmtv", "bfmtv" to "fr_bfmtv", "l equipe" to "fr_lequipe", "lequipe" to "fr_lequipe",
        "canal plus" to "fr_canalplus", "canal plus foot" to "fr_cplusfoot", "canal plus sport" to "fr_cplussport", "canal plus sport 360" to "fr_cplus360",
        "la 1" to "es_la1", "tve 1" to "es_la1", "la 2" to "es_la2", "tve 2" to "es_la2",
        "antena 3" to "es_antena3", "cuatro" to "es_cuatro", "telecinco" to "es_telecinco", "la sexta" to "es_lasexta", "lasexta" to "es_lasexta",
        "movistar laliga" to "es_mlaliga", "m laliga" to "es_mlaliga", "m plus laliga" to "es_mlaliga", "movistar plus laliga" to "es_mlaliga",
        "movistar liga de campeones" to "es_mcamp", "m liga de campeones" to "es_mcamp", "m plus liga de campeones" to "es_mcamp",
        "dazn laliga" to "es_daznlaliga", "dazn f1" to "es_daznf1",
        "rai 1" to "it_rai1", "rai uno" to "it_rai1", "rai 2" to "it_rai2", "rai due" to "it_rai2", "rai 3" to "it_rai3", "rai tre" to "it_rai3",
        "canale 5" to "it_canale5", "italia 1" to "it_italia1", "rete 4" to "it_rete4", "la7" to "it_la7", "la 7" to "it_la7",
        "sky sport uno" to "it_skyuno", "sky sport calcio" to "it_skycalcio", "sky sport motogp" to "it_skymotogp",
        "npo 1" to "nl_npo1", "npo 2" to "nl_npo2", "npo 3" to "nl_npo3",
        "rtl 4" to "nl_rtl4", "rtl 5" to "nl_rtl5", "rtl 7" to "nl_rtl7", "rtl 8" to "nl_rtl8", "sbs 6" to "nl_sbs6", "sbs6" to "nl_sbs6",
        "ziggo sport" to "nl_ziggo", "ziggo sport select" to "nl_ziggo", "ziggo sport voetbal" to "nl_ziggovoetbal", "ziggo sport racing" to "nl_ziggoracing",
        "trt 1" to "tr_trt1", "trt1" to "tr_trt1", "trt spor" to "tr_trtspor", "trt haber" to "tr_trthaber",
        "show tv" to "tr_showtv", "star tv" to "tr_startv", "kanal d" to "tr_kanald", "tv 8" to "tr_tv8", "tv8" to "tr_tv8",
        "s sport 1" to "tr_ssport1", "s sport" to "tr_ssport1", "s sport 2" to "tr_ssport2",
        "rtp 1" to "pt_rtp1", "rtp 2" to "pt_rtp2", "sic" to "pt_sic", "tvi" to "pt_tvi",
        "tvp 1" to "pl_tvp1", "tvp 2" to "pl_tvp2", "tvp sport" to "pl_tvpsport", "polsat" to "pl_polsat", "tvn" to "pl_tvn",
        "ert 1" to "gr_ert1", "ert 2" to "gr_ert2", "ert 3" to "gr_ert3", "ant1" to "gr_ant1",
        "al jazeera" to "ar_aljazeera", "al jazeera arabic" to "ar_aljazeera", "al jazeera english" to "ar_aljazeeraen",
        "al arabiya" to "ar_alarabiya", "mbc 1" to "ar_mbc1", "mbc 2" to "ar_mbc2", "mbc 3" to "ar_mbc3", "mbc 4" to "ar_mbc4",
        "mbc action" to "ar_mbcaction", "mbc max" to "ar_mbcmax", "mbc drama" to "ar_mbcdrama",
        "supersport premier league" to "za_sspl", "ss premier league" to "za_sspl",
        "supersport football" to "za_ssfootball", "supersport grandstand" to "za_ssgrandstand",
        "supersport motorsport" to "za_ssmotorsport", "supersport tennis" to "za_sstennis",
        "supersport action" to "za_ssaction", "supersport cricket" to "za_sscricket",
        "supersport rugby" to "za_ssrugby", "supersport golf" to "za_ssgolf", "supersport laliga" to "za_sslaliga",
        "optus sport 1" to "au_optus1", "fox cricket" to "au_foxcricket", "fox league" to "au_foxleague", "fox footy" to "au_foxfooty"
    )

    fun isPlaceholderProgramTitle(title: String?): Boolean {
        val t = title?.trim().orEmpty()
        if (t.isEmpty()) return true
        if (placeholderTitleRegex.matches(t)) return true
        return t.none { it.isLetter() }
    }

    fun isPlaceholderSchedule(progs: List<EpgProgram>?, checkUtcMs: Long): Boolean {
        if (progs.isNullOrEmpty()) return true
        val current = progs.firstOrNull { it.isLiveAt(checkUtcMs) }
        if (current != null && isPlaceholderProgramTitle(current.title)) return true

        val winStart = checkUtcMs - 2L * 3_600_000L
        val winEnd = checkUtcMs + 18L * 3_600_000L
        var checked = 0
        var dummy = 0
        for (p in progs) {
            if (p.endUtcMs < winStart || p.startUtcMs > winEnd) continue
            checked++
            if (isPlaceholderProgramTitle(p.title)) dummy++
            if (checked >= 12) break
        }
        if (checked == 0) {
            for (p in progs.take(12)) {
                checked++
                if (isPlaceholderProgramTitle(p.title)) dummy++
            }
        }
        return checked > 0 && (dummy * 10 >= checked * 6)
    }

    fun isPlaceholderCatchupList(progs: List<EpgProgram>?): Boolean {
        if (progs.isNullOrEmpty()) return true
        val slice = progs.take(24)
        val dummy = slice.count { isPlaceholderProgramTitle(it.title) }
        return dummy * 2 >= slice.size
    }

    fun getNormalizedCandidates(normalized: String, country: String): List<String> {
        if (normalized.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        out.add(normalized)

        // 1. Strip trailing country code ("bbc one uk" -> "bbc one", "hbo de" -> "hbo")
        val noTrailCc = trailingCountryRegex.replace(normalized, "").trim()
        if (noTrailCc.length >= 2) out.add(noTrailCc)

        // 2. Strip global TV carrier/package prefix ("yes sport 3" -> "sport 3", "virgin bbc 1" -> "bbc 1")
        for (cur in out.toList()) {
            val stripped = globalCarrierPrefixRegex.replace(cur, "").trim()
            if (stripped.length >= 2) out.add(stripped)
        }

        // 3. Toggle trailing "tv" suffix ("hala" <-> "hala tv", "rtl" <-> "rtl tv")
        for (cur in out.toList()) {
            if (cur.endsWith(" tv", ignoreCase = true) && cur.length > 4) {
                out.add(cur.dropLast(3).trim())
            } else if (cur.length >= 3 && !cur.endsWith(" tv", ignoreCase = true) && !cur.all { it.isDigit() }) {
                out.add("$cur tv")
            }
        }
        return out.toList()
    }

    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        var s = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKD)
        repeat(2) { s = prefixRegex.replace(s, "") }
        s = bracketRegex.replace(s, " ")
        s = s.replace("+", " plus ").replace("&", " and ")
        s = s.lowercase(Locale.ROOT)
        s = qualityRegex.replace(s, " ")
        s = punctRegex.replace(s, " ")
        s = qualityRegex.replace(s, " ")
        s = spacesRegex.replace(s, " ").trim()
        return s
    }

    fun extractNumbersKey(normalized: String): String {
        if (normalized.isEmpty()) return ""
        return numRegex.findAll(normalized).map { it.groupValues[1] }.joinToString(",")
    }

    fun getCanonicalAlias(normalized: String, country: String): String {
        if (normalized.isEmpty()) return ""
        canonicalAliases[normalized]?.let { return it }
        if (country.isNotEmpty()) {
            canonicalAliases["$normalized ${country.lowercase(Locale.ROOT)}"]?.let { return it }
        }
        if (country.equals("IL", ignoreCase = true) && normalized.startsWith("sport ")) {
            val n = normalized.removePrefix("sport ").trim()
            if (n in listOf("1", "2", "3", "4", "5")) return "il_sport_$n"
        }
        val m = dynamicNetRegex.matchEntire(normalized)
        if (m != null) {
            var net = m.groupValues[1].replace(" ", "").lowercase(Locale.ROOT)
            if (net == "btsport") net = "tntsport"
            if (net.endsWith("s") && net !in setOf("cbs", "tbs", "nos", "mts")) net = net.dropLast(1)
            val num = m.groupValues[2]
            val cc = if (country.isEmpty()) "any" else country.lowercase(Locale.ROOT)
            return "${cc}_${net}_$num"
        }
        return ""
    }

    // Asked about every channel of a server, and there may be tens of thousands: made once
    private val nameCountryRegex = Regex("^\\s*[\\[\\(|*★●▶◆◉]*\\s*([A-Z]{2,6})\\s*[\\]\\)|:_\\-/•·]")
    private val categoryCountryRegex = Regex("^\\s*[\\[\\(|*]*\\s*([A-Z]{2,6})\\s*[\\]\\)|:_\\-/•·]")
    private class CountryWord(val first: String, val inside: String, val last: String, val country: String)
    private val countryWords by lazy { countryPrefixMap.filterKeys { it.length >= 2 }.map { (k, v) -> CountryWord("$k ", " $k ", " $k", v) } }

    fun detectCountry(name: String, category: String, tvgId: String): String {
        if (name.any { it in '\u0590'..'\u05FF' }) return "IL"
        if (name.any { it in '\u0600'..'\u06FF' }) return "AR"
        val dotSuffix = tvgId.substringAfterLast('.', "").uppercase(Locale.ROOT)
        countryPrefixMap[dotSuffix]?.let { return it }

        val prefixMatch = nameCountryRegex.find(name.trim().uppercase(Locale.ROOT))
        if (prefixMatch != null) {
            countryPrefixMap[prefixMatch.groupValues[1]]?.let { return it }
        }
        val catPrefix = categoryCountryRegex.find(category.trim().uppercase(Locale.ROOT))
        if (catPrefix != null) {
            countryPrefixMap[catPrefix.groupValues[1]]?.let { return it }
        }
        val probe = "$name $category".uppercase(Locale.ROOT)
        for (word in countryWords) {
            if (probe.startsWith(word.first) || probe.contains(word.inside) || probe.endsWith(word.last)) return word.country
        }
        val low = "$name $category".lowercase(Locale.ROOT)
        return when {
            low.contains("israel") || low.contains("sport 5") || low.contains("charlton") || low.contains("keshet") || low.contains("reshet") -> "IL"
            low.contains("sky sports") || low.contains("tnt sports") || low.contains("bt sport") || low.contains("bbc ") || low.contains("itv ") -> "UK"
            low.contains("espn") || low.contains("fs1") || low.contains("fs2") || low.contains("nfl ") || low.contains("nba tv") -> "US"
            low.contains("bundesliga") || low.contains("prosieben") || low.contains("das erste") || low.contains("zdf") -> "DE"
            low.contains("movistar") || low.contains("laliga") || low.contains("antena 3") -> "ES"
            low.contains("canal+") || low.contains("rmc sport") || low.contains("tf1") || low.contains("france 2") -> "FR"
            low.contains("rai ") || low.contains("canale 5") || low.contains("sky sport calcio") -> "IT"
            low.contains("ziggo") || low.contains("npo ") || low.contains("sbs6") -> "NL"
            low.contains("trt ") || low.contains("tivibu") || low.contains("turkiye") || low.contains("turkey") -> "TR"
            low.contains("polsat") || low.contains("tvp ") -> "PL"
            low.contains("sport tv") || low.contains("rtp ") -> "PT"
            low.contains("cosmote") || low.contains("novasports") -> "GR"
            low.contains("digi sport") -> "RO"
            low.contains("arena sport") || low.contains("sport klub") -> "RS"
            low.contains("supersport") -> "ZA"
            low.contains("tsn") || low.contains("sportsnet") -> "CA"
            low.contains("optus") || low.contains("fox league") -> "AU"
            low.contains("mbc ") || low.contains("alkass") || low.contains("ad sports") -> "AR"
            else -> ""
        }
    }

    fun isSportsChannel(name: String, category: String): Boolean {
        val hay = "$name $category".lowercase(Locale.ROOT)
        return sportsKeywords.any { hay.contains(it) }
    }

    fun computeSimilarity(normA: String, normB: String, countryA: String, countryB: String): Double {
        if (normA.isEmpty() || normB.isEmpty()) return 0.0
        if (normA == normB) return if (countryA.isNotEmpty() && countryA == countryB) 1.0 else 0.94

        val numsA = extractNumbersKey(normA)
        val numsB = extractNumbersKey(normB)
        if (numsA != numsB) return 0.0

        val tokA = normA.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokB = normB.split(' ').filter { it.isNotEmpty() }.toSet()
        if (tokA.isEmpty() || tokB.isEmpty()) return 0.0
        val inter = tokA.count { it in tokB }
        val jaccard = inter.toDouble() / (tokA.size + tokB.size - inter).toDouble()

        val cA = normA.replace(" ", "")
        val cB = normB.replace(" ", "")
        val maxLen = maxOf(cA.length, cB.length)
        val lev = if (maxLen == 0) 0.0 else 1.0 - (levenshtein(cA, cB).toDouble() / maxLen.toDouble())

        var score = jaccard * 0.55 + lev * 0.45
        if (countryA.isNotEmpty() && countryB.isNotEmpty()) {
            score += if (countryA == countryB) 0.08 else -0.10
        }
        return score.coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
