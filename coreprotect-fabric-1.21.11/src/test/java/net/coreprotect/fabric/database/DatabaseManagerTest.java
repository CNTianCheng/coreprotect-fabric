package net.coreprotect.fabric.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import net.coreprotect.fabric.CoreProtectFabric;
import net.coreprotect.fabric.testsupport.TestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Database tests against a real (temporary) SQLite file - no Minecraft server is started.
 *
 * <p>They cover the parts of {@link DatabaseManager} that carry data safety: the v3 schema, the
 * one-time v2 -> v3 dictionary migration, the LIKE escaping that keeps {@code b:_} from matching
 * every block, the purge guard against a missing cutoff, and the counts budget path that must
 * report "unknown" instead of throwing.
 */
class DatabaseManagerTest {

    private static final String[] V3_TABLES = {
            "co_state", "co_name", "co_world", "co_action",
            "co_block", "co_container", "co_item", "co_sign", "co_entity",
            "co_session", "co_command", "co_chat", "co_user", "co_user_uuid"
    };

    @TempDir
    Path tempDir;

    private final List<Connection> opened = new ArrayList<>();
    private final List<DatabaseManager> managers = new ArrayList<>();

    @BeforeAll
    static void installInstance() {
        // applyPragmas()/syncModePragma() read CoreProtectFabric.instance().config()
        TestSupport.installInstance();
    }

    /**
     * Closes everything that could still hold a file handle on the temporary database: the
     * connections opened by the test and the per-thread read connections {@link DatabaseManager}
     * caches. Windows refuses to delete a locked file, so leaving those open would fail the
     * {@code @TempDir} cleanup instead of the test.
     */
    @AfterEach
    @SuppressWarnings("unchecked")
    void closeConnections() {
        for (DatabaseManager manager : managers) {
            Object cached = TestSupport.get(manager, "readConnections");
            if (cached instanceof Set<?> connections) {
                for (Object item : new ArrayList<>(connections)) {
                    if (item instanceof Connection c) {
                        closeQuietly(c);
                    }
                }
                ((Set<Object>) connections).clear();
            }
        }
        managers.clear();
        for (Connection c : opened) {
            closeQuietly(c);
        }
        opened.clear();
    }

    private static void closeQuietly(Connection c) {
        try {
            if (!c.isClosed()) {
                c.close();
            }
        } catch (SQLException ignored) {
            // a failed close must not hide the test result
        }
    }

    // ------------------------------------------------------------------
    // Schema and migrations
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a fresh database is created with the complete v3 schema")
    void createsV3Schema() throws Exception {
        Path db = tempDir.resolve("fresh.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);

        initialize(manager, c);

        assertEquals(3, userVersion(c));
        for (String table : V3_TABLES) {
            assertTrue(tableExists(c, table), "missing table " + table);
        }
        // the dictionary ids replaced the text columns
        for (String column : new String[]{"name_id", "wid_id", "action_id", "old_id", "new_id", "meta"}) {
            assertTrue(hasColumn(c, "co_block", column), "co_block." + column);
        }
        for (String column : new String[]{"user", "wid", "action"}) {
            assertFalse(hasColumn(c, "co_block", column), "co_block." + column + " must be gone in v3");
        }
        // the position/time indexes make r: lookups and history scans usable
        for (String index : new String[]{"idx_block_pos", "idx_block_time", "idx_entity_pos", "idx_sign_time"}) {
            assertTrue(indexExists(c, index), "missing index " + index);
        }
        // the widened container/item columns that make a rollback of an enchanted stack possible
        assertTrue(hasColumn(c, "co_container", "nbt"));
        assertTrue(hasColumn(c, "co_item", "nbt"));
    }

    @Test
    @DisplayName("initialising an existing v3 database again keeps its rows")
    void schemaInitIsIdempotent() throws Exception {
        Path db = tempDir.resolve("again.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);
        initialize(manager, c);

        execute(c, "INSERT INTO co_name(id, name) VALUES (1, 'Alice')");
        execute(c, "INSERT INTO co_world(id, wid) VALUES (1, 'minecraft:overworld')");
        execute(c, "INSERT INTO co_block(time, name_id, wid_id, x, y, z, type) VALUES (1000, 1, 1, 0, 64, 0, 0)");

        initialize(manager, c);

        assertEquals(3, userVersion(c));
        assertEquals(1, count(c, "SELECT COUNT(*) FROM co_block"));
        assertEquals(1, count(c, "SELECT COUNT(*) FROM co_name"));
    }

    @Test
    @DisplayName("a v3 database from an older build gets the columns added that were introduced later")
    void addsColumnsToAnOlderV3Database() throws Exception {
        Path db = tempDir.resolve("older-v3.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);
        execute(c, "CREATE TABLE co_command (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "name_id INTEGER NOT NULL, message TEXT NOT NULL)");
        execute(c, "CREATE TABLE co_user (user TEXT PRIMARY KEY, language TEXT)");
        execute(c, "PRAGMA user_version=3");

        initialize(manager, c);

        assertTrue(hasColumn(c, "co_command", "wid_id"), "co_command.wid_id");
        assertTrue(hasColumn(c, "co_user", "uuid"), "co_user.uuid");
        assertTrue(tableExists(c, "co_user_uuid"));
        assertTrue(indexExists(c, "idx_command_world"));
    }

    @Test
    @DisplayName("a v2 database is migrated to v3: text user/world/action become dictionary ids")
    void migratesV2ToV3() throws Exception {
        Path db = tempDir.resolve("legacy.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);
        createLegacyV2(c);

        initialize(manager, c);

        assertEquals(3, userVersion(c));
        assertEquals(1, count(c, "SELECT COUNT(*) FROM co_block"));
        assertEquals(1, count(c, "SELECT COUNT(*) FROM co_chat"));
        for (String column : new String[]{"user", "wid", "action"}) {
            assertFalse(hasColumn(c, "co_block", column), "co_block." + column + " must be dropped");
        }
        for (String column : new String[]{"name_id", "wid_id", "action_id"}) {
            assertTrue(hasColumn(c, "co_block", column), "co_block." + column);
        }
        // the ids point at the dictionary rows that carry the original text
        assertEquals("Alice|minecraft:overworld|block", firstString(c,
                "SELECT n.name || '|' || w.wid || '|' || a.action FROM co_block b "
                        + "JOIN co_name n ON n.id = b.name_id JOIN co_world w ON w.id = b.wid_id "
                        + "JOIN co_action a ON a.id = b.action_id"));
        assertEquals("Bob|minecraft:nether|-block", firstString(c,
                "SELECT n.name || '|' || w.wid || '|' || a.action FROM co_item i "
                        + "JOIN co_name n ON n.id = i.name_id JOIN co_world w ON w.id = i.wid_id "
                        + "JOIN co_action a ON a.id = i.action_id"));
        // a table without a world column keeps working; the column is added afterwards
        assertEquals("Dave", firstString(c,
                "SELECT n.name FROM co_chat ch JOIN co_name n ON n.id = ch.name_id"));
        assertTrue(hasColumn(c, "co_chat", "wid_id"), "co_chat.wid_id is added after the migration");
        assertTrue(hasColumn(c, "co_container", "nbt"), "co_container.nbt is added after the migration");
        // dictionary rows nobody references are dropped again (the pre-existing 'Ghost' row)
        assertEquals(0, count(c, "SELECT COUNT(*) FROM co_name WHERE name = 'Ghost'"));
        assertEquals(4, count(c, "SELECT COUNT(*) FROM co_name"));
        assertEquals(3, count(c, "SELECT COUNT(*) FROM co_world"));
        assertEquals(3, count(c, "SELECT COUNT(*) FROM co_action"));
        // the pre-migration copy is the safety net the log lines promise
        Path backup = db.resolveSibling(db.getFileName() + ".bak-v2");
        assertTrue(Files.exists(backup), "missing migration backup " + backup);
        assertTrue(Files.size(backup) > 0L);
    }

    @Test
    @DisplayName("the migration is not repeated on an already migrated database")
    void migrationIsSkippedForV3() throws Exception {
        Path db = tempDir.resolve("already-v3.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);
        initialize(manager, c);

        initialize(manager, c);

        assertEquals(3, userVersion(c));
        assertFalse(Files.exists(db.resolveSibling(db.getFileName() + ".bak-v2")),
                "a v3 database must not get a v2 backup on every start");
    }

    // ------------------------------------------------------------------
    // LIKE escaping
    // ------------------------------------------------------------------

    @Test
    @DisplayName("likeEscape prefixes %, _ and \\ so they are matched literally")
    void likeEscapeEscapesWildcards() {
        assertEquals("", likeEscape(null));
        assertEquals("", likeEscape(""));
        assertEquals("stone", likeEscape("stone"));
        assertEquals("minecraft:stone", likeEscape("minecraft:stone"));
        assertEquals("50\\%", likeEscape("50%"));
        assertEquals("co\\_pper", likeEscape("co_pper"));
        assertEquals("a\\\\b", likeEscape("a\\b"));
        assertEquals("\\%\\_\\\\", likeEscape("%_\\"));
    }

    @Test
    @DisplayName("with ESCAPE the pattern matches literally: '_' and '%' stop being wildcards")
    void escapedPatternMatchesLiterally() throws Exception {
        Path db = tempDir.resolve("escape.db");
        Connection c = connect(db);
        execute(c, "CREATE TABLE names(name TEXT)");
        execute(c, "INSERT INTO names(name) VALUES ('minecraft:stone'), ('copper_ore'), "
                + "('copperXore'), ('100% legit')");

        // without ESCAPE, '_' is a single-character wildcard: both ore rows match
        assertEquals(2, matching(c, "copper_ore"), "unescaped '_' matches any character");
        assertEquals(1, matching(c, escaped("copper_ore")), "escaped '_' only matches the literal underscore");

        // '%' as user input must not turn the filter into "match everything"
        assertEquals(4, matching(c, "%"), "unescaped % matches every row");
        assertEquals(1, matching(c, escaped("%")), "escaped % only matches the literal percent sign");
        assertEquals(1, matching(c, escaped("stone")));
    }

    @Test
    @DisplayName("a b: value with '_' does not delete blocks the player did not name")
    void purgeBlockFilterDoesNotTreatUnderscoreAsWildcard() throws Exception {
        Path db = tempDir.resolve("purge-escape.db");
        DatabaseManager manager = manager(db);
        Connection writer = connect(db);
        initialize(manager, writer);
        execute(writer, "INSERT INTO co_state(id, state) VALUES (1, 'minecraft:stone')");
        execute(writer, "INSERT INTO co_name(id, name) VALUES (1, 'Alice')");
        execute(writer, "INSERT INTO co_world(id, wid) VALUES (1, 'minecraft:overworld')");
        execute(writer, "INSERT INTO co_block(time, name_id, wid_id, x, y, z, type, old_id, new_id) "
                + "VALUES (100, 1, 1, 0, 64, 0, 0, 1, 1)");
        execute(writer, "INSERT INTO co_container(time, name_id, wid_id, x, y, z, type, amount) "
                + "VALUES (100, 1, 1, 0, 64, 0, 0, 1)");

        Criteria criteria = new Criteria();
        criteria.time = 500L;
        criteria.action = "block";
        // "st_ne" would match minecraft:stone if the pattern were not escaped
        criteria.block = "st_ne";
        Long deleted = purge(manager, writer, criteria);

        assertEquals(1L, deleted, "only the container row is older than the cutoff and unfiltered by b:");
        assertEquals(1, count(writer, "SELECT COUNT(*) FROM co_block"), "the stone row must survive");
    }

    @Test
    @DisplayName("a b: purge filter only deletes matching blocks and never turns into a full wipe")
    void purgeBlockFilterIsEscapedAndSelective() throws Exception {
        Path db = tempDir.resolve("purge-block.db");
        DatabaseManager manager = manager(db);
        Connection writer = connect(db);
        initialize(manager, writer);
        execute(writer, "INSERT INTO co_state(id, state) VALUES (1, 'minecraft:stone'), (2, 'minecraft:dirt')");
        execute(writer, "INSERT INTO co_name(id, name) VALUES (1, 'Alice')");
        execute(writer, "INSERT INTO co_world(id, wid) VALUES (1, 'minecraft:overworld')");
        execute(writer, "INSERT INTO co_block(time, name_id, wid_id, x, y, z, type, old_id, new_id) VALUES "
                + "(100, 1, 1, 0, 64, 0, 0, 2, 1), " // dirt -> stone
                + "(100, 1, 1, 1, 64, 0, 0, 2, 2), " // dirt -> dirt
                + "(900, 1, 1, 2, 64, 0, 0, 1, 2)"); // newer than the cutoff
        // a container row older than the cutoff: b: is not applied to it, the cutoff is
        execute(writer, "INSERT INTO co_container(time, name_id, wid_id, x, y, z, type, amount) "
                + "VALUES (100, 1, 1, 0, 64, 0, 0, 1)");

        Criteria criteria = new Criteria();
        criteria.time = 500L;
        criteria.action = "block";
        criteria.block = "stone";
        Long deleted = purge(manager, writer, criteria);

        assertEquals(2L, deleted, "one stone block row plus the container row");
        assertEquals(2, count(writer, "SELECT COUNT(*) FROM co_block"));
        assertEquals(1, count(writer, "SELECT COUNT(*) FROM co_block WHERE time = 900"));
    }

    @Test
    @DisplayName("a purge with a missing cutoff is refused instead of wiping the database")
    void purgeWithoutCutoffReturnsNull() throws Exception {
        Path db = tempDir.resolve("purge-guard.db");
        DatabaseManager manager = manager(db);

        assertNull(manager.purge(new Criteria()));
        assertNull(manager.purge(0L));
        assertNull(manager.purge(-5L));
        assertNull(manager.purge((Criteria) null));
        assertFalse(manager.isOpen());
    }

    @Test
    @DisplayName("a purge deletes every row older than the cutoff in one transaction")
    void purgeDeletesRowsOlderThanCutoff() throws Exception {
        Path db = tempDir.resolve("purge.db");
        DatabaseManager manager = manager(db);
        Connection writer = connect(db);
        initialize(manager, writer);
        execute(writer, "INSERT INTO co_name(id, name) VALUES (1, 'Alice')");
        execute(writer, "INSERT INTO co_world(id, wid) VALUES (1, 'minecraft:overworld')");
        execute(writer, "INSERT INTO co_action(id, action) VALUES (1, 'block')");
        execute(writer, "INSERT INTO co_block(time, name_id, wid_id, x, y, z, type, action_id) VALUES "
                + "(100, 1, 1, 0, 64, 0, 0, 1), (200, 1, 1, 1, 64, 0, 0, 1), (900, 1, 1, 2, 64, 0, 0, 1)");
        execute(writer, "INSERT INTO co_container(time, name_id, wid_id, x, y, z, type, amount) VALUES "
                + "(100, 1, 1, 0, 64, 0, 0, 1), (900, 1, 1, 0, 64, 0, 0, 1)");
        execute(writer, "INSERT INTO co_sign(time, name_id, wid_id, x, y, z, data) VALUES (100, 1, 1, 0, 64, 0, '[]')");
        execute(writer, "INSERT INTO co_session(time, name_id, wid_id) VALUES (900, 1, 1)");

        Criteria criteria = new Criteria();
        criteria.time = 500L;
        criteria.action = "block";
        Long deleted = purge(manager, writer, criteria);

        assertEquals(4L, deleted, "2 block rows + 1 container row + 1 sign row");
        assertEquals(1, count(writer, "SELECT COUNT(*) FROM co_block"));
        assertEquals(1, count(writer, "SELECT COUNT(*) FROM co_container"));
        assertEquals(0, count(writer, "SELECT COUNT(*) FROM co_sign"));
        assertEquals(1, count(writer, "SELECT COUNT(*) FROM co_session"));
    }

    // ------------------------------------------------------------------
    // Counts
    // ------------------------------------------------------------------

    @Test
    @DisplayName("counts() reports 0 for every empty table, in parallel and in sequence")
    void countsOnEmptyDatabase() throws Exception {
        Path db = tempDir.resolve("counts.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);
        initialize(manager, c);

        long[] parallel = manager.counts();
        assertEquals(8, parallel.length, "one entry per log table");
        for (long value : parallel) {
            assertEquals(0L, value);
        }

        long[] sequential = manager.countsSequential();
        assertEquals(8, sequential.length);
        for (long value : sequential) {
            assertEquals(0L, value);
        }
        assertEquals(0L, manager.count("co_block"));
        assertEquals(0L, manager.count("not_a_table"), "an unknown table counts as 0, it must not throw");
    }

    @Test
    @DisplayName("counts() reports -1 when a table cannot be counted instead of throwing")
    void countsReportUnknownOnFailure() {
        Path db = tempDir.resolve("missing-tables.db");
        DatabaseManager manager = manager(db);

        long[] counts = manager.counts();

        assertEquals(8, counts.length);
        for (long value : counts) {
            assertEquals(-1L, value, "a failed count must be -1, not 0 and not an exception");
        }
        assertFalse(manager.isOpen());
    }

    // ------------------------------------------------------------------
    // Pragmas / misc
    // ------------------------------------------------------------------

    @Test
    @DisplayName("read connections are opened query-only with the configured cache size")
    void readConnectionAppliesPragmas() throws Exception {
        Path db = tempDir.resolve("pragmas.db");
        DatabaseManager manager = manager(db);
        Connection c = connect(db);
        initialize(manager, c);

        Connection reader = (Connection) TestSupport.call(manager, "readConnection", new Class<?>[0]);
        assertTrue(reader != null);
        try (Statement st = reader.createStatement()) {
            try (ResultSet rs = st.executeQuery("PRAGMA query_only")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "a read connection must not be able to write");
            }
            try (ResultSet rs = st.executeQuery("PRAGMA cache_size")) {
                assertTrue(rs.next());
                assertTrue(rs.getLong(1) < 0L, "cache_size is expected in KiB (negative value)");
            }
        }
    }

    @Test
    @DisplayName("database.syncMode is validated before it is concatenated into a PRAGMA")
    void syncModeIsValidated() {
        CoreProtectFabric mod = TestSupport.installInstance();
        String original = mod.config().database.syncMode;
        try {
            mod.config().database.syncMode = "normal";
            assertEquals("NORMAL", syncModePragma());
            mod.config().database.syncMode = " Extra ";
            assertEquals("EXTRA", syncModePragma());
            mod.config().database.syncMode = "turbo";
            assertEquals("FULL", syncModePragma(), "an unknown mode falls back to FULL");
            mod.config().database.syncMode = null;
            assertEquals("FULL", syncModePragma());
        } finally {
            mod.config().database.syncMode = original;
        }
    }

    @Test
    @DisplayName("dbPath() exposes the resolved path and the manager starts closed")
    void pathAndOpenState() {
        Path db = tempDir.resolve("state.db");
        DatabaseManager manager = manager(db);

        assertEquals(db, manager.dbPath());
        assertFalse(manager.isOpen());
        assertFalse(manager.readFailed());
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private DatabaseManager manager(Path db) {
        DatabaseManager manager = new DatabaseManager();
        TestSupport.set(manager, "dbPath", db);
        managers.add(manager);
        return manager;
    }

    private Connection connect(Path db) throws Exception {
        Class.forName("org.sqlite.JDBC");
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
        opened.add(c);
        return c;
    }

    private static void initialize(DatabaseManager manager, Connection c) {
        TestSupport.call(manager, "initSchema", new Class<?>[]{Connection.class}, c);
    }

    /** Runs a purge with the writer connection wired in, then reports the returned row count. */
    private static Long purge(DatabaseManager manager, Connection writer, Criteria criteria) {
        TestSupport.set(manager, "conn", writer);
        TestSupport.set(manager, "open", Boolean.TRUE);
        Long deleted = manager.purge(criteria);
        TestSupport.set(manager, "open", Boolean.FALSE);
        TestSupport.set(manager, "conn", null);
        return deleted;
    }

    private static String likeEscape(String raw) {
        return (String) TestSupport.callStatic(DatabaseManager.class, "likeEscape",
                new Class<?>[]{String.class}, raw);
    }

    private static String syncModePragma() {
        return (String) TestSupport.callStatic(DatabaseManager.class, "syncModePragma", new Class<?>[0]);
    }

    /** {@code %value%} with the user input escaped - the shape both query builders use. */
    private static String escaped(String raw) {
        return "%" + likeEscape(raw) + "%";
    }

    /** Rows of {@code names} matching the pattern with the ESCAPE clause the query builders use. */
    private static long matching(Connection c, String pattern) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM names WHERE name LIKE ? ESCAPE '\\'")) {
            ps.setString(1, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }
    }

    private static void execute(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    private static String firstString(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static long userVersion(Connection c) throws SQLException {
        return count(c, "PRAGMA user_version");
    }

    private static boolean tableExists(Connection c, String table) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean indexExists(Connection c, String index) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='index' AND name=?")) {
            ps.setString(1, index);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean hasColumn(Connection c, String table, String column) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equals(rs.getString(2))) return true;
            }
        }
        return false;
    }

    /**
     * A database in the shape the previous release left behind: dictionary-compressed states
     * ({@code co_state}) but still text {@code user}/{@code wid}/{@code action} columns, its own
     * indexes, and {@code user_version=2}.
     */
    private static void createLegacyV2(Connection c) throws SQLException {
        String position = "x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL";
        execute(c, "CREATE TABLE co_block (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, " + position + ", type INTEGER NOT NULL, "
                + "old_id INTEGER, new_id INTEGER, action TEXT, meta TEXT)");
        execute(c, "CREATE INDEX idx_block_pos ON co_block(wid, x, y, z)");
        execute(c, "CREATE INDEX idx_block_user ON co_block(user)");
        execute(c, "CREATE INDEX idx_block_time ON co_block(time, user)");

        execute(c, "CREATE TABLE co_container (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, " + position + ", type INTEGER NOT NULL, "
                + "data_id INTEGER, amount INTEGER NOT NULL)");
        execute(c, "CREATE INDEX idx_container_pos ON co_container(wid, x, y, z)");
        execute(c, "CREATE INDEX idx_container_user ON co_container(user)");

        execute(c, "CREATE TABLE co_item (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, " + position + ", action TEXT, data_id INTEGER, "
                + "amount INTEGER NOT NULL)");
        execute(c, "CREATE INDEX idx_item_pos ON co_item(wid, x, y, z)");
        execute(c, "CREATE INDEX idx_item_user ON co_item(user)");

        execute(c, "CREATE TABLE co_sign (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, " + position + ", data TEXT NOT NULL)");
        execute(c, "CREATE INDEX idx_sign_pos ON co_sign(wid, x, y, z)");
        execute(c, "CREATE INDEX idx_sign_user ON co_sign(user)");

        execute(c, "CREATE TABLE co_entity (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, " + position + ", data_id INTEGER, action TEXT)");
        execute(c, "CREATE INDEX idx_entity_user ON co_entity(user)");

        execute(c, "CREATE TABLE co_session (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, action TEXT)");
        execute(c, "CREATE INDEX idx_session_user ON co_session(user)");

        execute(c, "CREATE TABLE co_command (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, wid TEXT NOT NULL, message TEXT NOT NULL)");
        execute(c, "CREATE INDEX idx_command_user ON co_command(user)");

        // chat had no world column yet: the migration must not assume it exists
        execute(c, "CREATE TABLE co_chat (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, "
                + "user TEXT NOT NULL, message TEXT NOT NULL)");
        execute(c, "CREATE INDEX idx_chat_user ON co_chat(user)");

        // an unusable dictionary row that the post-migration GC has to remove
        execute(c, "CREATE TABLE co_name (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
        execute(c, "INSERT INTO co_name(name) VALUES ('Ghost')");

        execute(c, "INSERT INTO co_block(time, user, wid, x, y, z, type, old_id, new_id, action) "
                + "VALUES (1000, 'Alice', 'minecraft:overworld', 1, 2, 3, 0, 10, 11, 'block')");
        execute(c, "INSERT INTO co_container(time, user, wid, x, y, z, type, data_id, amount) "
                + "VALUES (1000, 'Alice', 'minecraft:overworld', 1, 2, 3, 1, 12, 5)");
        execute(c, "INSERT INTO co_item(time, user, wid, x, y, z, action, data_id, amount) "
                + "VALUES (1000, 'Bob', 'minecraft:nether', 5, 6, 7, '-block', 12, 1)");
        execute(c, "INSERT INTO co_sign(time, user, wid, x, y, z, data) "
                + "VALUES (1000, 'Bob', 'minecraft:nether', 5, 6, 7, '[\"a\",\"b\",\"\",\"\"]')");
        execute(c, "INSERT INTO co_entity(time, user, wid, x, y, z, data_id, action) "
                + "VALUES (1000, 'Carol', 'minecraft:the_end', 8, 9, 10, 13, 'kill')");
        execute(c, "INSERT INTO co_session(time, user, wid, action) "
                + "VALUES (1000, 'Alice', 'minecraft:overworld', NULL)");
        execute(c, "INSERT INTO co_command(time, user, wid, message) "
                + "VALUES (1000, 'Alice', 'minecraft:overworld', '/co lookup')");
        execute(c, "INSERT INTO co_chat(time, user, message) VALUES (1000, 'Dave', 'hello')");

        execute(c, "PRAGMA user_version=2");
    }
}
