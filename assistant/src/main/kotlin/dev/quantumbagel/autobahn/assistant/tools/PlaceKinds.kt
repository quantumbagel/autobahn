// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import java.text.Normalizer

/**
 * What a search for places asks for. [kinds]: OpenStreetMap's words for that kind of place, such as `fuel`; empty where it is only a name.
 * [cuisine]: its word for the food. [name]: what is left, which can only be a name or a part of one. [whole] is all of it, for a place that is
 * called what a kind is called: "Burger King".
 */
data class PlaceWish(val kinds: Set<String>, val cuisine: String?, val name: List<String>, val whole: List<String>)

/**
 * Kinds of places in the words people use, in the languages Autobahn's own words are in. No model picks a kind: it only passes on what was said.
 * The words are in lower case and without accents. A plural in s, es, n or en is understood by itself.
 */
object PlaceKinds {
    private class Kind(val values: Set<String>, words: String) {
        val words = words.split('|').map { it.trim() }
    }

    private fun kind(values: String, words: String) = Kind(values.split(' ').toSet(), words)

    private val KINDS = listOf(
        kind("fuel", "gas station|gas|gasoline|petrol station|petrol|filling station|service station|fuel station|fuel|tankstelle|tanken|benzin|station service|" +
                "station essence|essence|gasolinera|estacion de servicio|gasolina|benzinaio|distributore di benzina|distributore|stazione di servizio|benzina|" +
                "posto de gasolina|posto de combustivel|bomba de gasolina|tankstation|benzinestation|benzinepomp|benzine"),
        kind("charging_station", "charging station|charger|ev charger|ev charging|car charger|electric charger|electric car charger|fast charger|supercharger|ladestation|ladesaule|" +
                "schnelllader|borne de recharge|station de recharge|estacion de carga|punto de recarga|cargador|colonnina di ricarica|colonnina|stazione di ricarica|carregador|" +
                "posto de carregamento|estacao de carregamento|laadpaal|laadstation|snellader"),
        kind("pharmacy", "pharmacy|pharmacie|drugstore|drug store|chemist|apotheke|farmacia|apotheek"),
        kind("chemist", "drogerie|drogeriemarkt|drogisterij"),
        kind("cafe coffee", "coffee shop|coffee place|coffee|cafe|espresso|kaffee|cafeteria|caffe|koffie|koffiezaak|koffietent"),
        kind("restaurant", "restaurant|gaststatte|restaurante|ristorante|trattoria"),
        kind("restaurant fast_food", "place to eat|somewhere to eat|something to eat|food|lunch|dinner|essen|manger|comida|comer|mangiare|eten"),
        kind("fast_food", "fast food|fast food restaurant|drive through|drive thru|takeaway|takeout|schnellimbiss|imbiss|restauration rapide|comida rapida|lanchonete|fastfood|snackbar"),
        kind("ice_cream", "ice cream|ice cream shop|eisdiele|eis|glacier|heladeria|gelateria|gelato|sorveteria|gelataria|ijssalon|ijs"),
        kind("bakery", "bakery|backerei|boulangerie|panaderia|panetteria|panificio|padaria|bakkerij|bakker"),
        kind("supermarket", "supermarket|grocery store|grocery|groceries|supermarkt|lebensmittel|supermarche|supermercado|supermercato|alimentari"),
        kind("convenience kiosk", "convenience store|corner store|mini mart|minimarket|kiosk|spati|superette|loja de conveniencia|avondwinkel"),
        kind("alcohol wine beverages", "liquor store|wine shop|wine store|getrankemarkt|caviste|licoreria|enoteca|slijterij"),
        kind("atm", "atm|cash machine|cashpoint|geldautomat|bankautomat|distributeur de billets|distributeur|cajero automatico|cajero|bancomat|caixa eletronico|multibanco|" +
                "geldautomaat|pinautomaat"),
        kind("bank", "bank|banque|banco|banca"),
        kind("parking", "parking lot|parking garage|parking space|parking|car park|place to park|somewhere to park|parkplatz|parkhaus|stationnement|aparcamiento|estacionamiento|" +
                "parcheggio|estacionamento|parque de estacionamento|parkeerplaats|parkeergarage|parkeren"),
        kind("toilets", "restroom|bathroom|toilet|public toilet|washroom|wc|toilette|klo|bano|aseo|bagno|servizi igienici|banheiro|casa de banho"),
        kind("hospital", "hospital|emergency room|er|krankenhaus|notaufnahme|hopital|urgences|urgencias|ospedale|pronto soccorso|pronto socorro|ziekenhuis|spoedeisende hulp"),
        kind("doctors clinic", "doctor|urgent care|clinic|arzt|arztpraxis|medecin|medico|dottore|dokter|huisarts"),
        kind("dentist", "dentist|zahnarzt|dentiste|dentista|tandarts"),
        kind("veterinary", "vet|veterinarian|animal hospital|tierarzt|veterinaire|veterinario|dierenarts"),
        kind("hotel motel guest_house hostel", "hotel|motel|place to stay|somewhere to stay|place to sleep|unterkunft|alojamiento|hostal|albergo|pousada|overnachting"),
        kind("car_repair", "mechanic|car repair|auto repair|auto repair shop|repair shop|tire shop|werkstatt|autowerkstatt|garagiste|garage|taller mecanico|taller|officina|meccanico|" +
                "gommista|oficina|mecanico|borracharia|autogarage"),
        kind("car_parts", "auto parts|auto parts store|car parts|autoteile|pieces auto|repuestos|ricambi auto|autopecas|auto onderdelen"),
        kind("post_office", "post office|postamt|postfiliale|post|bureau de poste|la poste|oficina de correos|correos|ufficio postale|posta|correios|postkantoor"),
        kind("police", "police station|police|polizei|commissariat|gendarmerie|comisaria|policia|polizia|carabinieri|questura|delegacia|politiebureau|politie"),
        kind("fire_station", "fire station|feuerwehr|caserne de pompiers|bomberos|vigili del fuoco|bombeiros|brandweer"),
        kind("library", "library|libraries|public library|public libraries|bibliothek|bucherei|bibliotheque|biblioteca|bibliotheek"),
        kind("park", "park|parc|parque|parco"),
        kind("playground", "playground|spielplatz|aire de jeux|parque infantil|parco giochi|parquinho|speeltuin"),
        kind("dog_park", "dog park|hundewiese|parc a chiens|parque para perros|area cani|hondenpark"),
        kind("cinema", "movie theater|movie theatre|movies|cinema|kino|cine|bioscoop"),
        kind("theatre", "theater|theatre|teatro"),
        kind("museum", "museum|musee|museo|museu"),
        kind("zoo", "zoo|dierentuin"),
        kind("bar pub biergarten", "bar|pub|kneipe|biergarten|boteco|kroeg"),
        kind("hardware doityourself", "hardware store|home improvement store|baumarkt|bricolage|quincaillerie|ferreteria|ferramenta|loja de ferragens|bouwmarkt"),
        kind("department_store", "department store|kaufhaus|grand magasin|grandes almacenes|grande magazzino|loja de departamentos|warenhuis"),
        kind("mall", "shopping mall|mall|shopping center|shopping centre|einkaufszentrum|centre commercial|centro comercial|centro commerciale|winkelcentrum"),
        kind("clothes", "clothing store|clothes store|kleidergeschaft|magasin de vetements|tienda de ropa|negozio di abbigliamento|loja de roupas|kledingwinkel"),
        kind("shoes", "shoe store|shoe shop|schuhgeschaft|magasin de chaussures|zapateria|negozio di scarpe|sapataria|schoenenwinkel"),
        kind("books", "bookstore|book store|bookshop|buchhandlung|librairie|libreria|livraria|boekhandel|boekwinkel"),
        kind("electronics computer mobile_phone", "electronics store|elektronikmarkt|magasin d electronique|tienda de electronica|negozio di elettronica|loja de eletronicos|elektronicawinkel"),
        kind("florist", "florist|flower shop|blumenladen|fleuriste|floristeria|fioraio|floricultura|bloemenwinkel"),
        kind("bicycle", "bike shop|bicycle shop|fahrradladen|magasin de velos|tienda de bicicletas|negozio di biciclette|loja de bicicletas|fietsenwinkel"),
        kind("pet", "pet store|pet shop|tierhandlung|zoohandlung|animalerie|tienda de mascotas|negozio di animali|dierenwinkel"),
        kind("hairdresser", "hairdresser|hair salon|barber|barbershop|friseur|coiffeur|peluqueria|parrucchiere|cabeleireiro|kapper"),
        kind("laundry dry_cleaning", "laundromat|laundry|dry cleaner|waschsalon|reinigung|laverie|pressing|lavanderia|wasserette|stomerij"),
        kind("optician", "optician|optiker|opticien|optica|ottico"),
        kind("viewpoint", "viewpoint|scenic overlook|lookout|aussichtspunkt|point de vue|mirador|punto panoramico|mirante|uitkijkpunt"),
        kind("picnic_site", "picnic area|picnic site|rastplatz|aire de pique nique|merendero|area picnic|picknickplaats"),
        // The map's tiles don't have these two as a kind, so they are looked for by their name.
        kind("car_wash", "car wash|waschanlage|waschstrasse|lavage auto|lavado de coches|autolavado|autolavaggio|lava jato|lavagem de carros|autowasstraat|wasstraat"),
        kind("rest_area", "rest area|rest stop|raststatte|aire de repos|area de descanso|area de servicio|area di sosta|area de servico|verzorgingsplaats"),
        kind("school", "school|schule|ecole|escuela|scuola|escola"),
        kind("ferry_terminal", "ferry|ferry terminal|fahranleger|gare maritime"),
        kind("station", "train station|railway station|bahnhof|gare|estacion de tren|stazione|estacao de trem|treinstation"),
        kind("bus_station", "bus station|busbahnhof|gare routiere|estacion de autobuses|autostazione|rodoviaria|busstation"),
    )

    /** OpenStreetMap's `cuisine`, and what people call it. Whatever they add ("a Mexican restaurant") says the kind. */
    private val CUISINES = listOf(
        "mexican" to "mexican|mexican food|taco|burrito|mexikanisch|mexikaner|mexicain|mexicano|mexicana|messicano|mexicaans", "pizza" to "pizza|pizzeria|pizza place",
        "burger" to "burger|burger place|hamburger|hamburguesa", "chinese" to "chinese|chinese food|chinesisch|chinese|chinois|chino|cinese|chines|chinees",
        "italian" to "italian|italian food|italienisch|italiener|italien|italiano|italiaans", "indian" to "indian|indian food|indisch|inder|indien|indio|indiano|indiaas",
        "thai" to "thai|thai food|thailandisch|thailandais|tailandes|tailandese|thais", "japanese" to "japanese|japanese food|japanisch|japonais|japones|giapponese|japans",
        "sushi" to "sushi", "korean" to "korean|korean food|koreanisch|coreen|coreano|koreaans", "vietnamese" to "vietnamese|vietnamese food|pho|vietnamesisch|vietnamien|vietnamita|vietnamees",
        "greek" to "greek|greek food|griechisch|grieche|grec|griego|greco|grego|grieks", "turkish" to "turkish|turkish food|turkisch|turc|turco|turks", "kebab" to "kebab|kebap|doner",
        "american" to "american food|diner|amerikanisch", "french" to "french food|franzosisch|francais|frances|francese|frans", "spanish" to "spanish food|tapas|spanisch",
        "barbecue" to "barbecue|bbq|barbeque|grill|churrascaria", "sandwich" to "sandwich|sub shop|bocadillo|panini|broodje", "chicken" to "fried chicken|chicken|wings",
        "seafood" to "seafood|fish restaurant|fischrestaurant|fruits de mer|marisqueria|pesce", "steak_house" to "steakhouse|steak house|steak", "donut" to "donut|doughnut",
        "breakfast" to "breakfast|brunch|pancake|fruhstuck|petit dejeuner|desayuno|colazione|cafe da manha|ontbijt",
    ).map { (value, words) -> value to words.split('|') }

    /** Around a kind these only say which one of them, or where. In a name they can be all there is: "Best Buy", "Good Company". */
    private val WHICH = phrases(
        "the|a|an|some|any|nearest|closest|next|good|best|cheap|nice|open now|open|that is|that's|thats|near me|nearby|near here|close by|around here|around me|on the way|for me|" +
                "der|die|das|den|dem|ein|eine|einen|einer|nachste|nachsten|nachstes|nachster|in der nahe|geoffnet|offen|offene|le|la|les|un|une|le plus proche|la plus proche|pres d ici|ouvert|ouverte|" +
                "el|los|las|una|mas cercano|mas cercana|cerca de mi|cerca|abierto|abierta|il|lo|l|uno|piu vicino|piu vicina|vicino a me|qui vicino|aperto|aperta|o|os|as|um|uma|mais proximo|" +
                "mais proxima|perto de mim|perto|aberto|aberta|de|het|een|dichtstbijzijnde|in de buurt|shop|store|place|laden|magasin|tienda|negozio|loja|winkel",
    )

    /** Around a name, only these say nothing of it. */
    private val WHERE = phrases("the nearest|nearest|the closest|closest|the next|near me|nearby|near here|close by|around here|around me|open now|on the way|in der nahe|le plus proche|cerca de mi|vicino a me|perto de mim|in de buurt")

    private fun phrases(all: String) = all.split('|').sortedByDescending { it.length }

    fun of(query: String): PlaceWish {
        val said = plain(query)
        val name = strip(said, WHERE)
        val cuisine = CUISINES.flatMap { (value, words) -> words.map { value to it } }.filter { (_, w) -> has(said, w) }.maxByOrNull { (_, w) -> w.length }
        val rest = cuisine?.let { without(said, it.second) } ?: said
        val kind = KINDS.flatMap { k -> k.words.map { k to it } }.filter { (_, w) -> has(rest, w) }.maxByOrNull { (_, w) -> w.length }
        val left = strip(kind?.let { without(rest, it.second) } ?: rest, WHICH)
        val kinds = kind?.first?.values ?: if (cuisine != null) EATING else emptySet()
        return PlaceWish(if (cuisine != null) kinds + EATING else kinds, cuisine?.first, words(left), words(name))
    }

    /** What to call a place that has no name on the map: "Gas station". */
    fun label(value: String): String =
        (KINDS.firstOrNull { value in it.values }?.words?.first() ?: value.replace('_', ' ')).replaceFirstChar { it.uppercase() }

    /** It names a kind of place, and none in particular. Not "the zoo": a town has one, and a map finds it by that. */
    fun only(text: String): Boolean = of(text).let { it.name.isEmpty() && (it.kinds - ONE_IN_TOWN).isNotEmpty() } || strip(plain(text), WHICH).isEmpty() && text.isNotBlank()

    /** As names and what was said are compared: "McDonald's" is "mcdonalds", "7-Eleven" is "7 eleven". */
    fun plain(text: String): String = Normalizer.normalize(text.lowercase().replace("\u00df", "ss"), Normalizer.Form.NFD).replace(MARKS, "").replace(APOSTROPHE, "")
        .replace(OTHER, " ").trim()

    private fun words(text: String) = text.split(' ').filter { it.isNotEmpty() }

    /** The word as it is, or a plural of it. */
    private fun regex(words: String) = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(words)}(?:s|es|n|en)?(?![\\p{L}\\p{N}])")

    private val compiled = HashMap<String, Regex>()

    private fun of(words: String, make: (String) -> Regex): Regex = synchronized(compiled) { compiled.getOrPut(words) { make(words) } }

    private fun has(text: String, words: String) = words in text && of(words, ::regex).containsMatchIn(text)

    private fun without(text: String, words: String) = of(words, ::regex).replaceFirst(text, " ").replace(SPACES, " ").trim()

    /** Takes [phrases] off both ends, as long as there are any. */
    private fun strip(text: String, phrases: List<String>): String {
        var t = text
        while (true) {
            val next = phrases.firstNotNullOfOrNull { p ->
                when {
                    t == p -> ""
                    t.startsWith("$p ") -> t.removePrefix("$p ")
                    t.endsWith(" $p") -> t.removeSuffix(" $p")
                    else -> null
                }
            } ?: return t
            t = next.trim()
        }
    }

    private val ONE_IN_TOWN = setOf("zoo", "library", "museum", "theatre", "mall", "school", "station", "bus_station", "ferry_terminal", "police", "fire_station", "viewpoint")
    private val EATING = setOf("restaurant", "fast_food")
    private val MARKS = Regex("\\p{Mn}+")
    private val APOSTROPHE = Regex("['\u2019\u2018`]")
    private val OTHER = Regex("[^\\p{L}\\p{N}]+")
    private val SPACES = Regex("\\s+")
}
