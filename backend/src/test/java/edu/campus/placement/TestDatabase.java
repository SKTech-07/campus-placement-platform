package edu.campus.placement;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import org.testcontainers.mysql.MySQLContainer;

/** Each suite gets a separate, empty MySQL schema. CI uses Testcontainers by default. */
public final class TestDatabase implements AutoCloseable {
    private final MySQLContainer container;
    public final String url, username, password;

    public TestDatabase(String suite) {
        String port=System.getProperty("placement.test.mysql.port");
        if (port==null) {
            // The container URL replaces the application URL, including its Connector/J UTC settings.
            container=new MySQLContainer("mysql:8.4.13")
                    .withUrlParam("connectionTimeZone","UTC")
                    .withUrlParam("forceConnectionTimeZoneToSession","true")
                    .withTmpFs(Map.of("/var/lib/mysql","rw"));
            container.start();
            url=container.getJdbcUrl(); username=container.getUsername(); password=container.getPassword();
            return;
        }
        container=null;
        int number=Integer.parseInt(port);
        if (number<1024 || number>65535 || number==3306 || number==3307)
            throw new IllegalArgumentException("Use a dedicated test instance");
        String base=System.getProperty("placement.test.mysql.schema","");
        if (!base.matches("placement_phase1_test_[a-z0-9]+") || !suite.matches("http|schema"))
            throw new IllegalArgumentException("Use disposable test schemas");
        url="jdbc:mysql://127.0.0.1:"+number+"/"+base+"_"+suite+"?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";
        username="root"; password="";
        try (var db=DriverManager.getConnection(url,username,password); var statement=db.createStatement();
             var data=statement.executeQuery("SELECT VERSION(),COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
            data.next();
            if (!data.getString(1).startsWith("8.4.") || data.getLong(2)!=0)
                throw new IllegalStateException("An empty MySQL 8.4 test schema is required");
        } catch (SQLException e) { throw new IllegalStateException("Cannot connect to the disposable test schema",e); }
    }
    @Override public void close() { if (container!=null) container.stop(); }
}
