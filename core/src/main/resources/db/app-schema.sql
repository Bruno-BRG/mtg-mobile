CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL);

CREATE TABLE IF NOT EXISTS profile (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    name TEXT NOT NULL,
    remote_user_id INTEGER,
    title TEXT NOT NULL DEFAULT '',
    avatar_icon TEXT NOT NULL DEFAULT 'crown',
    avatar_color TEXT NOT NULL DEFAULT 'gold',
    default_sleeve TEXT NOT NULL DEFAULT 'classic',
    default_playmat TEXT NOT NULL DEFAULT 'classic',
    card_art_mode TEXT NOT NULL DEFAULT 'full',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

-- remote_id is the deck's id on the server once synced, remote_updated_at its updated_at there at that sync. version counts
-- local edits and base_version is the local version at the last sync, so sync can tell a local change, a remote
-- change and a conflict apart.
CREATE TABLE IF NOT EXISTS decks (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    remote_id INTEGER UNIQUE,
    name TEXT NOT NULL,
    format TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    commander_name TEXT,
    color_identity TEXT NOT NULL DEFAULT '',
    sleeve_style TEXT NOT NULL DEFAULT 'classic',
    playmat_style TEXT NOT NULL DEFAULT 'classic',
    is_public INTEGER NOT NULL DEFAULT 0,
    origin TEXT NOT NULL DEFAULT 'local',
    version INTEGER NOT NULL DEFAULT 1,
    base_version INTEGER,
    remote_updated_at TEXT,
    deleted INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS deck_cards (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deck_id INTEGER NOT NULL REFERENCES decks (id) ON DELETE CASCADE,
    scryfall_id TEXT,
    card_name TEXT NOT NULL,
    quantity INTEGER NOT NULL,
    zone TEXT NOT NULL DEFAULT 'mainboard',
    finish TEXT NOT NULL DEFAULT 'nonfoil'
);
CREATE INDEX IF NOT EXISTS deck_cards_deck ON deck_cards (deck_id);

CREATE TABLE IF NOT EXISTS game_tables (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    code TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    format TEXT NOT NULL,
    max_players INTEGER NOT NULL,
    starting_life INTEGER NOT NULL,
    clock_seconds INTEGER,
    status TEXT NOT NULL DEFAULT 'open',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS table_seats (
    table_code TEXT NOT NULL REFERENCES game_tables (code) ON DELETE CASCADE,
    seat INTEGER NOT NULL,
    holder TEXT,
    deck_id INTEGER,
    bot_level TEXT,
    owner_name TEXT,
    PRIMARY KEY (table_code, seat)
);

-- The match journal, as in the server: the seats as started, then every accepted choice in order.
CREATE TABLE IF NOT EXISTS matches (
    match_id TEXT PRIMARY KEY,
    table_code TEXT NOT NULL,
    seed INTEGER NOT NULL,
    seats_json TEXT NOT NULL,
    status TEXT NOT NULL,
    forge_revision TEXT NOT NULL,
    winner_seat INTEGER,
    clock_seconds INTEGER,
    uploaded INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS matches_table ON matches (table_code, status);

CREATE TABLE IF NOT EXISTS match_choices (
    match_id TEXT NOT NULL REFERENCES matches (match_id) ON DELETE CASCADE,
    seq INTEGER NOT NULL,
    seat INTEGER NOT NULL,
    prompt_id INTEGER NOT NULL,
    option_id INTEGER NOT NULL,
    option_key TEXT NOT NULL,
    bank_after_ms INTEGER,
    PRIMARY KEY (match_id, seq)
);

-- The pods the player drafts in with bots. The player always holds seat 0; state_json is the engine's DraftPod.State.
CREATE TABLE IF NOT EXISTS drafts (
    code TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    set_code TEXT NOT NULL,
    set_name TEXT NOT NULL,
    status TEXT NOT NULL,
    state_json TEXT,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS draft_seats (
    draft_code TEXT NOT NULL REFERENCES drafts (code) ON DELETE CASCADE,
    seat INTEGER NOT NULL,
    bot_name TEXT,
    deck_id INTEGER,
    build_json TEXT,
    PRIMARY KEY (draft_code, seat)
);

CREATE TABLE IF NOT EXISTS draft_tables (
    draft_code TEXT NOT NULL REFERENCES drafts (code) ON DELETE CASCADE,
    table_code TEXT NOT NULL,
    PRIMARY KEY (draft_code, table_code)
);

-- Small values the app keeps between starts: the server address, the mode, the last sync, versions installed.
CREATE TABLE IF NOT EXISTS settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
