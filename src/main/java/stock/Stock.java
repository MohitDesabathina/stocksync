package stock;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class Stock implements AutoCloseable {
    final JdbcTemplate db;
    final TransactionTemplate tx;
    static final List<String> channels=List.of("Web","Market","Store");
    final Map<String,String> names=new ConcurrentHashMap<>();
    private io.lettuce.core.RedisClient redis;
    private io.lettuce.core.api.StatefulRedisConnection<String,String> cache;
    Stock(DataSource ds){
        db=new JdbcTemplate(ds);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.setTimeout(10);
        db.execute("""
            CREATE TABLE IF NOT EXISTS product(
             sku text PRIMARY KEY,label text NOT NULL,units int NOT NULL,held int NOT NULL DEFAULT 0,
             rev bigint NOT NULL DEFAULT 0,CHECK(held BETWEEN 0 AND units));
            CREATE TABLE IF NOT EXISTS sale(
             id uuid PRIMARY KEY,sku text REFERENCES product NOT NULL,channel text NOT NULL,
             qty int NOT NULL CHECK(qty>0),state text NOT NULL CHECK(state IN ('HELD','CANCELLED','SHIPPED')));
            CREATE TABLE IF NOT EXISTS replica(
             sku text REFERENCES product,channel text,available int NOT NULL,rev bigint NOT NULL,
             PRIMARY KEY(sku,channel));
            CREATE TABLE IF NOT EXISTS delivery(
             id bigserial PRIMARY KEY,sku text,channel text,available int NOT NULL,rev bigint NOT NULL,
             sent boolean NOT NULL DEFAULT false,FOREIGN KEY(sku,channel) REFERENCES replica,
             UNIQUE(sku,channel,rev));
            CREATE INDEX IF NOT EXISTS pending ON delivery(id) WHERE NOT sent;
            INSERT INTO product(sku,label,units) VALUES ('K01','Travel kettle',40),('M02','Stoneware mug',80),
             ('T03','Tea infuser',24) ON CONFLICT DO NOTHING;
            INSERT INTO replica SELECT sku,c,units-held,rev FROM product CROSS JOIN unnest(array['Web','Market','Store']) c
             ON CONFLICT DO NOTHING;
            CREATE TABLE IF NOT EXISTS movement(
              seq bigserial PRIMARY KEY, sku text REFERENCES product NOT NULL, rev bigint NOT NULL,
              kind text NOT NULL CHECK(kind IN ('OPENING','RESERVE','SHIPPED','CANCELLED','ADJUST')),
              reason text NOT NULL, request_id uuid, units_delta int NOT NULL, held_delta int NOT NULL,
              units int NOT NULL, held int NOT NULL, CHECK(held BETWEEN 0 AND units),
              CHECK((kind='OPENING')=(request_id IS NULL)),
              at_ms bigint NOT NULL DEFAULT floor(extract(epoch FROM clock_timestamp())*1000)::bigint
            );
            CREATE INDEX IF NOT EXISTS movement_recent ON movement(sku,seq DESC);
            CREATE UNIQUE INDEX IF NOT EXISTS movement_opening ON movement(sku) WHERE kind='OPENING';
            CREATE UNIQUE INDEX IF NOT EXISTS movement_adjustment ON movement(request_id) WHERE kind='ADJUST';
            INSERT INTO movement(sku,rev,kind,reason,units_delta,held_delta,units,held)
            SELECT sku,rev,'OPENING','MIGRATION',0,0,units,held FROM product p
            WHERE NOT EXISTS(SELECT FROM movement WHERE sku=p.sku) ON CONFLICT DO NOTHING;
            """);
        String port=System.getenv("STOCK_REDIS_PORT");
        if(port!=null&&!Boolean.getBoolean("stock.probe")){
            redis=io.lettuce.core.RedisClient.create(io.lettuce.core.RedisURI.builder().withHost("127.0.0.1").withPort(Integer.parseInt(port)).withTimeout(java.time.Duration.ofSeconds(1)).build());
            try{cache=redis.connect();}catch(io.lettuce.core.RedisException unavailable){cache=null;}
        }
    }
    public void close(){if(cache!=null)cache.close();if(redis!=null)redis.shutdown();}
    String label(String sku){
        if(cache!=null)try{
            var ops=cache.sync();
            String key="stocksync:catalog:v1:"+sku;
            String hit=ops.get(key);
            if(hit!=null)return hit;
            String name=lookup(sku);
            ops.setex(key,300,name);
            return name;
        }catch(io.lettuce.core.RedisException ignored){return lookup(sku);}
        return names.computeIfAbsent(sku,this::lookup);
    }
    String lookup(String sku){return db.queryForObject("SELECT label FROM product WHERE sku=?",String.class,sku);}
    record Order(UUID id,String sku,String channel,int qty){
        Order{
            if(id==null||sku==null||!sku.matches("[A-Z][0-9]{2}")||channel==null||
               !channels.contains(channel)||qty<1||qty>10000)throw new IllegalArgumentException();
        }
    }
    enum Reason { RECEIPT, DAMAGE, COUNT }
    record Adjustment(UUID id,String sku,int delta,Reason reason,Long expectedVersion){
        Adjustment {
            if(id==null || sku==null || !sku.matches("[A-Z][0-9]{2}") || delta==0 ||
                delta < -10000 || delta > 10000 || reason==null ||
                reason==Reason.RECEIPT && delta<0 || reason==Reason.DAMAGE && delta>0 ||
                expectedVersion==null || expectedVersion<0 || expectedVersion==Long.MAX_VALUE)
                throw new IllegalArgumentException();
        }
    }

    // Always called while the canonical product row is locked, in the same transaction
    // as the stock change and the three storefront snapshots.
    private void recordMovement(String sku,UUID request,String kind,String reason,int unitsDelta,int heldDelta){
        if(db.update("""
             INSERT INTO movement(sku,rev,kind,reason,request_id,units_delta,held_delta,units,held)
             SELECT sku,rev,?,?,?,?,?,units,held FROM product WHERE sku=?
             ON CONFLICT DO NOTHING
             """,kind,reason,request,unitsDelta,heldDelta,sku)!=1)throw new Conflict();
    }

    boolean adjust(Adjustment a){
        return tx.execute(t->{
            lock(a.sku);
            var prior=db.queryForList("""
                SELECT sku,rev,reason,units_delta FROM movement WHERE request_id=? AND kind='ADJUST'
                """,a.id);
            if(!prior.isEmpty()){
                var row=prior.getFirst();
                if(!a.sku.equals(row.get("sku")) || !a.reason.name().equals(row.get("reason")) ||
                    a.delta!=(int)row.get("units_delta") || a.expectedVersion+1!=(long)row.get("rev"))
                    throw new Conflict();
                return false;
            }
            int changed=db.update("""
                UPDATE product SET units=units+?, rev=rev+1
                WHERE sku=? AND rev=? AND units::bigint+? BETWEEN held AND 2147483647
                """,a.delta,a.sku,a.expectedVersion,a.delta);
            if(changed!=1)throw new Conflict();
            recordMovement(a.sku,a.id,"ADJUST",a.reason.name(),a.delta,0);
            enqueue(a.sku);
            return true;
        });
    }

    static class Conflict extends RuntimeException {}
    void lock(String sku){
        if(db.queryForList("SELECT sku FROM product WHERE sku=? FOR UPDATE",sku).isEmpty())throw new Conflict();
    }
    void enqueue(String sku){
        if(db.update("""
            INSERT INTO delivery(sku,channel,available,rev)
            SELECT p.sku,r.channel,p.units-p.held,p.rev FROM product p JOIN replica r USING(sku)
            WHERE p.sku=?
            """,sku)!=3)throw new Conflict();
    }
    String reserve(Order o){
        return tx.execute(s->{
            lock(o.sku);
            int n=db.update("INSERT INTO sale VALUES(?,?,?,?,'HELD') ON CONFLICT DO NOTHING",o.id,o.sku,o.channel,o.qty);
            if(n==0){
                var states=db.queryForList("SELECT state FROM sale WHERE id=? AND sku=? AND channel=? AND qty=?",
                    String.class,o.id,o.sku,o.channel,o.qty);
                if(states.isEmpty())throw new Conflict();
                return states.getFirst();
            }
            if(db.update("UPDATE product SET held=held+?,rev=rev+1 WHERE sku=? AND units-held>=?",o.qty,o.sku,o.qty)==0)
                throw new Conflict();
            recordMovement(o.sku,o.id,"RESERVE",o.channel,0,o.qty);
            enqueue(o.sku);
            return "HELD";
        });
    }
    String finish(UUID id,String action){
        if(!Set.of("SHIPPED","CANCELLED").contains(action))throw new IllegalArgumentException();
        return tx.execute(s->{
            var sales=db.queryForList("SELECT * FROM sale WHERE id=? FOR UPDATE",id);
            if(sales.isEmpty())throw new Conflict();
            var sale=sales.getFirst();
            if(action.equals(sale.get("state")))return action;
            if(!"HELD".equals(sale.get("state")))throw new Conflict();
            int qty=(Integer)sale.get("qty");
            String sku=(String)sale.get("sku");
            int shipped=action.equals("SHIPPED")?qty:0;
            if(db.update("UPDATE product SET held=held-?,units=units-?,rev=rev+1 WHERE sku=? AND held>=?",
                         qty,shipped,sku,qty)!=1)throw new Conflict();
            db.update("UPDATE sale SET state=? WHERE id=?",action,id);
            recordMovement(sku,id,action,(String)sale.get("channel"),-shipped,-qty);
            enqueue(sku);
            return action;
        });
    }
    int deliver(long id){
        return tx.execute(s->{
            if(db.update("UPDATE delivery SET sent=true WHERE id=?",id)==0)throw new Conflict();
            return db.update("""
                UPDATE replica r SET available=d.available,rev=d.rev FROM delivery d
                WHERE d.id=? AND (r.sku,r.channel)=(d.sku,d.channel) AND r.rev<d.rev
                """,id);
        });
    }
    int repair(){
        return tx.execute(s->{
            db.queryForList("SELECT sku FROM product ORDER BY sku FOR UPDATE");
            return db.update("""
                UPDATE replica r SET available=p.units-p.held,rev=p.rev FROM product p
                WHERE p.sku=r.sku AND (r.available,r.rev)<>(p.units-p.held,p.rev)
                """);
        });
    }
    Map<String,Object> state(){
        var read=new TransactionTemplate(tx.getTransactionManager());
        read.setIsolationLevel(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
        read.setReadOnly(true);
        read.setTimeout(10);
        return read.execute(status->snapshot());
    }
    Map<String,Object> movements(String sku,int offset,int limit){
        if(sku==null || !sku.isEmpty()&&!sku.matches("[A-Z][0-9]{2}") ||
                offset<0 || limit<1 || limit>100)throw new IllegalArgumentException();
        var read=new TransactionTemplate(tx.getTransactionManager());
        read.setIsolationLevel(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
        read.setReadOnly(true);
        return read.execute(t->Map.of(
            "matching",db.queryForObject("SELECT count(*) FROM movement WHERE ?='' OR sku=?",Long.class,sku,sku),
            "entries",db.queryForList("""
                SELECT * FROM movement WHERE ?='' OR sku=? ORDER BY seq DESC LIMIT ? OFFSET ?
                """,sku,sku,limit,offset)));
    }

    private Map<String,Object> snapshot(){
        var products=db.queryForList("""
            WITH transitions AS (
                SELECT *,lag(rev) OVER w prev_rev,lag(units) OVER w prev_units,lag(held) OVER w prev_held
                FROM movement WINDOW w AS (PARTITION BY sku ORDER BY seq)
            ), ledger AS (
                SELECT sku,max(rev) last_rev,
                    max(units) FILTER(WHERE kind='OPENING') opening_units,
                    max(held) FILTER(WHERE kind='OPENING') opening_held,
                    coalesce(sum(units_delta) FILTER(WHERE kind='ADJUST'),0) adjustments,
                    coalesce(-sum(units_delta) FILTER(WHERE kind='SHIPPED'),0) shipped,
                    sum(CASE WHEN kind='OPENING' THEN units ELSE units_delta END) ledger_units,
                    sum(CASE WHEN kind='OPENING' THEN held ELSE held_delta END) ledger_held,
                    bool_and(CASE WHEN prev_rev IS NULL THEN kind='OPENING'
                        ELSE kind<>'OPENING' AND rev-1=prev_rev
                            AND units::bigint-units_delta=prev_units AND held::bigint-held_delta=prev_held END) intact
                FROM transitions GROUP BY sku
            ), reserved AS (
                SELECT sku,sum(qty) order_held FROM sale WHERE state='HELD' GROUP BY sku
            )
            SELECT p.sku,p.units,p.held,p.units-p.held available,p.rev,l.opening_units,l.opening_held,
                l.adjustments,l.shipped,l.ledger_units,l.ledger_held,coalesce(r.order_held,0) order_held,
                coalesce(l.intact AND l.last_rev=p.rev AND l.ledger_units=p.units AND l.ledger_held=p.held
                    AND l.opening_units+l.adjustments-l.shipped=p.units
                    AND p.held=coalesce(r.order_held,0), false) reconciled
            FROM product p LEFT JOIN ledger l USING(sku) LEFT JOIN reserved r USING(sku) ORDER BY p.sku
            """);
        products.forEach(p->p.put("label",label((String)p.get("sku"))));
        return Map.of("products",products,
            "reconciled",products.stream().allMatch(row->Boolean.TRUE.equals(row.get("reconciled"))),
            "movements",db.queryForList("SELECT * FROM movement ORDER BY seq DESC LIMIT 60"),
            "replicas",db.queryForList("""
            SELECT r.*, (r.rev,r.available)=(p.rev,p.units-p.held) AS synced
            FROM replica r JOIN product p USING(sku) ORDER BY sku,channel
            """),"sales",db.queryForList("SELECT * FROM sale WHERE state='HELD' ORDER BY sku,id"),
            "queue",db.queryForList("SELECT * FROM delivery WHERE NOT sent ORDER BY id DESC LIMIT 60"),
            "pending",db.queryForObject("SELECT count(*) FROM delivery WHERE NOT sent",Long.class));
    }
}


