package stock;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static stock.Stock.*;

class MovementTest {
    static EmbeddedPostgres pg;
    static Stock app;

    @BeforeAll static void init() throws Exception {
        pg=Database.open(Files.createTempDirectory(Path.of("target"),"movement"));
        app=new Stock(pg.getPostgresDatabase());
    }
    @AfterAll static void close() throws Exception {
        if(app!=null)app.close();
        if(pg!=null)pg.close();
    }

    @Test void reserveAdjustAndFinish(){
        var order=new Stock.Order(UUID.randomUUID(),"K01","Web",35);
        app.reserve(order);
        var request=new Adjustment(UUID.randomUUID(),"K01",-5,Reason.DAMAGE,1L);
        assertTrue(app.adjust(request));
        assertFalse(app.adjust(request));
        assertThrows(Conflict.class,()->app.adjust(new Adjustment(request.id(),"K01",-4,Reason.DAMAGE,1L)));
        assertThrows(Conflict.class,()->app.adjust(new Adjustment(UUID.randomUUID(),"K01",-1,Reason.COUNT,2L)));
        assertThrows(Conflict.class,()->app.adjust(new Adjustment(UUID.randomUUID(),"K01",1,Reason.RECEIPT,1L)));
        app.finish(order.id(),"SHIPPED");
        assertFalse(app.adjust(request));
        assertEquals(4L,app.movements("K01",0,10).get("matching"));
        assertEquals(9L,app.db.queryForObject("SELECT count(*) FROM delivery WHERE sku='K01'",Long.class));
        assertEquals(true,app.state().get("reconciled"));
        app.tx.executeWithoutResult(t->{
            app.db.update("UPDATE product SET units=units+1 WHERE sku='K01'");
            assertEquals(false,app.state().get("reconciled"));
            t.setRollbackOnly();
        });
        assertEquals(true,app.state().get("reconciled"));
    }

    @Test void oneAdjustmentPerRevision()throws Exception{
        try(var pool=Executors.newFixedThreadPool(4)){
            var tasks=new ArrayList<Future<Boolean>>();
            for(int i=0;i<20;i++)tasks.add(pool.submit(()->{
                try{return app.adjust(new Adjustment(UUID.randomUUID(),"M02",10,Reason.RECEIPT,0L));}
                catch(Conflict stale){return false;}
            }));
            int successes=0;
            for(var task:tasks)if(task.get())successes++;
            assertEquals(1,successes);
        }
        assertEquals(90,app.db.queryForObject("SELECT units FROM product WHERE sku='M02'",Integer.class));
        assertEquals(2L,app.movements("M02",1,1).get("matching"));
        assertEquals(true,app.state().get("reconciled"));
        assertThrows(IllegalArgumentException.class,()->new Adjustment(UUID.randomUUID(),"M02",-1,Reason.RECEIPT,1L));
        assertThrows(IllegalArgumentException.class,()->new Adjustment(UUID.randomUUID(),"M02",1,Reason.DAMAGE,null));
    }

    @Test void openingSnapshotForExistingBalances(){
        var old=UUID.randomUUID();
        app.db.update("INSERT INTO product(sku,label,units,held,rev) VALUES('B04','Fixture',13,3,15)");
        app.db.update("INSERT INTO sale VALUES(?,'B04','Store',3,'HELD')",old);
        try(var upgraded=new Stock(pg.getPostgresDatabase())){
            assertEquals(1L,upgraded.movements("B04",0,10).get("matching"));
            assertEquals(true,upgraded.state().get("reconciled"));
            upgraded.finish(old,"CANCELLED");
        }
        try(var restarted=new Stock(pg.getPostgresDatabase())){
            assertEquals(2L,restarted.movements("B04",0,10).get("matching"));
            assertEquals(true,restarted.state().get("reconciled"));
        }
    }
}
