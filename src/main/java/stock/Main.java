package stock;

import com.zaxxer.hikari.*;
import java.nio.file.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

@SpringBootApplication

public class Main {
    public static void main(String[] args) throws Exception { var context=SpringApplication.run(Main.class,args);
        if(Boolean.getBoolean("stock.probe")){
            try(context){
                var web=(org.springframework.boot.web.server.context.WebServerApplicationContext)context;
                Path signal=Path.of(".runtime","probe-"+testId()+"-"+ProcessHandle.current().pid());
                Files.writeString(signal,Integer.toString(web.getWebServer().getPort()),StandardOpenOption.CREATE_NEW);
                for(int i=0;i<1200 && !Files.exists(Path.of(signal+".stop"));i++) Thread.sleep(100);
            }
        } }

    static String testId(){
        var id=System.getProperty("stock.testId","");
        if(!id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        return id;
    }
    @Bean(destroyMethod="close") Database database() throws Exception {return new Database();}
    @Bean(destroyMethod="close") HikariDataSource dataSource(Database database) {
        var config=new HikariConfig();
        config.setDataSource(database.source);
        config.setMaximumPoolSize(8);
        config.setConnectionTimeout(3000);
        return new HikariDataSource(config);
    }
    @Bean Stock stock(DataSource ds){return new Stock(ds);}
}
@RestController
@RequestMapping("/api")
class Controller {
    final Stock stock;
    Controller(Stock stock){this.stock=stock;}
    @GetMapping("/state") Map<String,Object> state(){return stock.state();}
    @PostMapping(value="/reserve",headers="X-Lab=local")
    Map<String,String> reserve(@RequestBody Stock.Order order){return Map.of("state",stock.reserve(order));}
    @PostMapping(value="/finish/{id}/{action}",headers="X-Lab=local")
    Map<String,String> finish(@PathVariable UUID id,@PathVariable String action){return Map.of("state",stock.finish(id,action));}
    @PostMapping(value="/deliver/{id}",headers="X-Lab=local")
    int deliver(@PathVariable long id){return stock.deliver(id);}
    @PostMapping(value="/repair",headers="X-Lab=local")
    int repair(){return stock.repair();}
    @PostMapping(value="/drain",headers="X-Lab=local")
    int drain(){return CatchUp.drain(stock,500).applied();}
    @PostMapping(value="/catch-up",headers="X-Lab=local")
    CatchUp.Result catchUp(@RequestParam(value="limit",defaultValue="500") int limit){
        return CatchUp.drain(stock,limit);
    }
    @PostMapping(value="/adjust",headers="X-Lab=local")
    Map<String,Boolean> adjust(@RequestBody Stock.Adjustment adjustment){
        return Map.of("applied",stock.adjust(adjustment));
    }
    @GetMapping("/movements")
    Map<String,Object> movements(@RequestParam(value="sku",defaultValue="") String sku,
                                @RequestParam(value="offset",defaultValue="0") int offset,
                                @RequestParam(value="limit",defaultValue="60") int limit){
        return stock.movements(sku,offset,limit);
    }
    @ExceptionHandler(Stock.Conflict.class) @ResponseStatus(HttpStatus.CONFLICT)
    void conflict(){}
    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalid(){}
}


