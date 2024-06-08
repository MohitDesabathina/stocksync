package stock;

import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class StockTest {
    static EmbeddedPostgres pg;
    static com.zaxxer.hikari.HikariDataSource pool;
    static Stock app;
    @BeforeAll static void init()throws Exception {
        pg=Database.open(Files.createTempDirectory(Path.of("target"),"test"));
        pool=new com.zaxxer.hikari.HikariDataSource();
        pool.setDataSource(pg.getPostgresDatabase());
        pool.setMaximumPoolSize(8);
        app=new Stock(pool);
    }
    @AfterAll static void end()throws Exception{
        if(pool!=null)pool.close();
        if(pg!=null)pg.close();
    }
    long count(String sql){return app.db.queryForObject(sql,Long.class);}
    @BeforeEach void reset(){
        app.db.execute("""
          TRUNCATE sale,delivery,movement RESTART IDENTITY;
          UPDATE product SET held=0,rev=0,units=40;
          UPDATE replica SET available=40,rev=0;
          INSERT INTO movement(sku,rev,kind,reason,units_delta,held_delta,units,held)
          SELECT sku,rev,'OPENING','MIGRATION',0,0,units,held FROM product;
          """);
    }
    Stock.Order order(int qty){return new Stock.Order(UUID.randomUUID(),"K01","Web",qty);}
    @Test void oversell()throws Exception{
        try(var workers=Executors.newFixedThreadPool(8)){
            var tasks=new ArrayList<Future<Boolean>>();
            for(int i=0;i<60;i++){
                var item=new Stock.Order(UUID.randomUUID(),"K01",Stock.channels.get(i%3),1);
                tasks.add(workers.submit(()->{try{app.reserve(item);return true;}catch(Stock.Conflict e){return false;}}));
            }
            int accepted=0;
            for(var task:tasks)if(task.get())accepted++;
            assertEquals(40,accepted);
            assertEquals(120,count("SELECT count(*) FROM delivery"));
            assertEquals(40,count("SELECT count(*) FROM sale"));
        }
    }
    @Test void retries(){
        var a=order(10);
        app.reserve(a);app.reserve(a);
        assertThrows(Stock.Conflict.class,()->app.reserve(new Stock.Order(a.id(),"K01","Market",10)));
        app.finish(a.id(),"CANCELLED");app.finish(a.id(),"CANCELLED");
        assertThrows(Stock.Conflict.class,()->app.finish(a.id(),"SHIPPED"));
        assertEquals("CANCELLED",app.reserve(a));
        var b=order(40);app.reserve(b);app.finish(b.id(),"SHIPPED");
        assertEquals(0,count("SELECT units FROM product WHERE sku='K01'"));
        assertEquals(12,count("SELECT count(*) FROM delivery"));
    }
    @Test void reordered(){
        app.reserve(order(3));app.reserve(order(2));
        for(int i=6;i>0;i--){
            assertEquals(i>3?1:0,app.deliver(i));
            assertEquals(0,app.deliver(i));
        }
        assertEquals(3,count("SELECT count(*) FROM replica WHERE available=35"));
        app.db.execute("UPDATE replica SET rev=777,available=777 WHERE channel='Market'");
        assertEquals(3,app.repair());
        assertEquals(0,app.repair());
    }
    @Test void rollback(){
        app.tx.executeWithoutResult(s->{app.reserve(order(5));s.setRollbackOnly();});
        assertEquals(0,count("SELECT count(*) FROM delivery"));
        assertEquals(0,count("SELECT sum(held) FROM product"));
        assertThrows(IllegalArgumentException.class,()->order(-1));
        assertThrows(Stock.Conflict.class,()->app.deliver(-1));
        assertEquals("Travel kettle",app.label("K01"));
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="full",matches="true")
    void load()throws Exception{
        app.db.update("UPDATE product SET units=10000 WHERE sku='K01'");
        app.db.update("UPDATE movement SET units=10000 WHERE sku='K01' AND kind='OPENING'");
        app.tx.executeWithoutResult(s->{for(int i=0;i<1000;i++)app.reserve(order(1));});
        var rows=new ArrayList<String>();rows.add("elapsed_ns");
        try(var workers=Executors.newFixedThreadPool(8)){
            var tasks=new ArrayList<Future<Long>>();
            for(int i=0;i<500;i++)tasks.add(workers.submit(()->{
                var o=order(1);long t=System.nanoTime();app.reserve(o);return System.nanoTime()-t;
            }));
            for(var task:tasks)rows.add(task.get().toString());
        }
        assertEquals(4500,count("SELECT count(*) FROM delivery"));
        assertEquals(1500,count("SELECT sum(held) FROM product"));
        Files.write(Path.of("target","hot.csv"),rows);
    }
}
