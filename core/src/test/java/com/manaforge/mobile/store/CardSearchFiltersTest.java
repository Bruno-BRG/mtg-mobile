package com.manaforge.mobile.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The offline card search reads the filters the server reads: the same cards and cases as its CardSearchFiltersApiTest. */
class CardSearchFiltersTest {

    @TempDir
    Path dir;

    private Db db;
    private Catalog catalog;
    private int next;

    @BeforeEach
    void cards() {
        db = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()));
        db.script("CREATE TABLE cards (id integer primary key autoincrement not null, scryfall_id varchar not null, "
                + "name varchar not null, mana_cost varchar not null default '', cmc double not null default 0, "
                + "type_line varchar not null default '', oracle_text text not null default '', flavor_text text null, "
                + "colors varchar not null default '', color_identity varchar not null default '', power varchar null, "
                + "toughness varchar null, loyalty varchar null, rarity varchar not null default 'common', "
                + "set_code varchar not null default '', set_name varchar not null default '', "
                + "collector_number varchar not null default '', artist varchar not null default '', "
                + "keywords varchar not null default '', image_art_crop varchar not null default '', "
                + "image_normal varchar not null default '');\n"
                + "CREATE UNIQUE INDEX cards_scryfall_id_unique ON cards (scryfall_id);\n");
        catalog = new Catalog(db);
        card("Dragon", "Legendary Creature — Dragon", "Flying", "R,U", "R,U", "mythic", 6);
        card("Whelp", "Creature — Dragon", "Flying", "R", "R", "common", 2);
        card("Bolt", "Instant", "Deals 3 damage.", "R", "R", "common", 1);
        card("Rock", "Artifact", "{T}: Add {C}{C}.", "", "", "uncommon", 1);
        card("Tundra", "Land — Plains Island", "({T}: Add {W} or {U}.)", "", "U,W", "rare", 0);
        card("Walker", "Legendary Planeswalker — Test", "Walker can be your commander.", "W", "W", "mythic", 4);
        card("Hidden", "Creature — Human // Legendary Creature — Demon", "", "B", "B", "rare", 3);
        card("Emblem", "Emblem", "Dragon", "R", "R", "mythic", 0);
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void filtersByTypeColourRarityAndCost() {
        found("t:dragon", "Dragon", "Whelp");
        found("t:dragon r:mythic", "Dragon");
        found("t:instant mv<=2", "Bolt");
        found("t:instant cmc>1");
        found("c:ur", "Dragon");
        found("c:red", "Bolt", "Dragon", "Whelp");
        found("c=r", "Bolt", "Whelp");
        found("c:colorless", "Rock", "Tundra");
        found("c:multicolor", "Dragon");
        found("id<=ur t:creature", "Dragon", "Whelp");
        found("id=2", "Dragon", "Tundra");
        found("c>r", "Dragon");
        found("c<ur mv>0", "Bolt", "Rock", "Whelp");
        found("r>=rare", "Dragon", "Hidden", "Tundra", "Walker");
        found("r:u", "Rock");
        found("t:\"dragon\" -r:mythic", "Whelp");
        found("T:Dragon wh", "Whelp");
    }

    @Test
    void thePagesQuickFiltersFindTheirCards() {
        found("is:commander", "Dragon", "Walker");
        found("t:artifact -t:creature -t:land o:\"{T}: Add\"", "Rock");
        found("t:land id=2 o:\"} or {\"", "Tundra");
        found("t:planeswalker", "Walker");
    }

    @Test
    void aTermThatIsNoFilterIsPartOfTheName() {
        card("Circle of Protection: Red", "Enchantment", "", "W", "W", "common", 2);
        card("Éowyn", "Creature", "", "W", "W", "rare", 3);

        found("protection: red", "Circle of Protection: Red");
        found("Éowyn", "Éowyn");
        found("order:edhrec");
        found("mv<=many");
        found("c:purple");
    }

    @Test
    void filtersAloneListTheMostReprintedFirst() {
        card("Whelp", "Creature — Dragon", "Flying", "R", "R", "common", 2);

        assertEquals(List.of("Whelp", "Dragon"), names("t:dragon"));
    }

    private void found(String query, String... names) {
        assertEquals(List.of(names), names(query).stream().sorted().toList(), query);
        assertEquals(names.length, catalog.count(query, ""), query);
    }

    private List<String> names(String query) {
        return catalog.search(query, 1, 24).stream().map(Catalog.Card::name).toList();
    }

    private void card(String name, String type, String text, String colors, String identity, String rarity, int cmc) {
        db.update("INSERT INTO cards (scryfall_id, name, type_line, oracle_text, colors, color_identity, rarity, cmc) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", "card-" + next++, name, type, text, colors, identity, rarity, cmc);
    }
}
