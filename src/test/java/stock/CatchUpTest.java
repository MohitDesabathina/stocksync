package stock;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

class CatchUpTest {
    static EmbeddedPostgres pg;
    static com.zaxxer.hikari.HikariDataSource pool;
    static Stock stock;

    @BeforeAll static void start() throws Exception {
        pg = Database.open(Files.createTempDirectory(Path.of("target"), "catchup"));
        pool = new com.zaxxer.hikari.HikariDataSource();
        pool.setDataSource(pg.getPostgresDatabase());
        stock = new Stock(pool);
    }

    @AfterAll static void stop() throws Exception {
        if (stock != null) stock.close();
        if (pool != null) pool.close();
        if (pg != null) pg.close();
    }

    @BeforeEach void reset() {
        stock.db.execute("""
            TRUNCATE sale,delivery,movement RESTART IDENTITY;
            UPDATE product SET units=500,held=0,rev=0;
            UPDATE replica SET available=500,rev=0;
            INSERT INTO movement(sku,rev,kind,reason,units_delta,held_delta,units,held)
            SELECT sku,rev,'OPENING','MIGRATION',0,0,units,held FROM product;
            """);
    }

    private void seed(int n) {
        stock.tx.executeWithoutResult(status -> {
            for (int i=0; i<n; i++)
                stock.reserve(new Stock.Order(UUID.randomUUID(),"K01","Web",1));
        });
    }

    private long count(String sql) { return stock.db.queryForObject(sql,Long.class); }

    @Test void coalescesAndRejectsStaleReplays() {
        seed(4);
        assertEquals(1,stock.deliver(12));
        assertEquals(new CatchUp.Result(11,8,2),CatchUp.drain(stock,500));
        assertEquals(0,stock.deliver(1));
        assertEquals(new CatchUp.Result(0,0,0),CatchUp.drain(stock,500));
        assertEquals(3,count("SELECT count(*) FROM replica WHERE rev=4 AND available=496"));
    }

    @Test void boundedAndAtomic() {
        seed(3);
        assertThrows(IllegalArgumentException.class,()->CatchUp.drain(stock,0));
        assertThrows(IllegalArgumentException.class,()->CatchUp.drain(stock,501));
        assertEquals(4,CatchUp.drain(stock,4).processed());
        stock.db.update("UPDATE delivery SET available=-1 WHERE id=9");
        assertThrows(Stock.Conflict.class,()->CatchUp.drain(stock,500));
        assertEquals(4,count("SELECT count(*) FROM delivery WHERE sent"));
        assertEquals(4,count("SELECT sum(rev) FROM replica"));
    }

    @Test void concurrentConsumersConverge() throws Exception {
        seed(50);
        try (var workers=Executors.newFixedThreadPool(4)) {
            var futures=new ArrayList<Future<?>>();
            futures.add(workers.submit(()->{for(int i=150;i>=1;i-=5) stock.deliver(i);}));
            for(int j=0;j<3;j++) futures.add(workers.submit(()->{
                for(int i=0;i<8;i++) CatchUp.drain(stock,11);
            }));
            for(var f:futures) f.get(20,TimeUnit.SECONDS);
        }
        CatchUp.drain(stock,500);
        assertEquals(0,count("SELECT count(*) FROM delivery WHERE NOT sent"));
        assertEquals(3,count("SELECT count(*) FROM replica WHERE rev=50 AND available=450"));
    }

    @Test @EnabledIfSystemProperty(named="full",matches="true")
    void compareManualDelivery() {
        seed(100);
        var ids=stock.db.queryForList("SELECT id FROM delivery ORDER BY id",Long.class);
        long start=System.nanoTime();
        ids.forEach(stock::deliver);
        long manual=System.nanoTime()-start;
        stock.db.execute("UPDATE delivery SET sent=false; UPDATE replica SET available=500,rev=0");
        start=System.nanoTime();
        var result=CatchUp.drain(stock,500);
        long bulk=System.nanoTime()-start;
        assertEquals(new CatchUp.Result(300,300,3),result);
        assertEquals(3,count("SELECT count(*) FROM replica WHERE rev=100 AND available=400"));
        System.out.printf(Locale.ROOT,"300 snapshots manual=%.3f ms bulk=%.3f ms%n",manual/1e6,bulk/1e6);
    }
}
