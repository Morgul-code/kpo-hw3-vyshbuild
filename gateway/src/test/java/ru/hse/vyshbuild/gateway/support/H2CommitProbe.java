package ru.hse.vyshbuild.gateway.support;

import java.sql.DriverManager;
import java.util.concurrent.CountDownLatch;

public final class H2CommitProbe {
    private H2CommitProbe() {
    }

    public static void main(String[] args) throws Exception {
        try (var connection = DriverManager.getConnection(args[0], "sa", "");
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE committed_value (id INT PRIMARY KEY)");
            connection.setAutoCommit(false);
            statement.executeUpdate("INSERT INTO committed_value VALUES (42)");
            connection.commit();
            System.out.println("COMMITTED");
            System.out.flush();
            // Родитель завершит JVM принудительно: close(), shutdown hooks и flush не выполнятся.
            new CountDownLatch(1).await();
        }
    }
}
