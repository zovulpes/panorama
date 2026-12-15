package panorama.kt4;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Подключение только по переменным окружения: секретов в исходниках нет. */
public final class Database {
    private Database() { }

    public static String url() {
        return System.getenv().getOrDefault("PANORAMA_DB_URL", "jdbc:postgresql://localhost:5432/panorama_kt4");
    }

    public static Connection connect() throws SQLException {
        String user = System.getenv().getOrDefault("PANORAMA_DB_USER", "postgres");
        String password = System.getenv("PANORAMA_DB_PASSWORD");
        if (password == null) {
            throw new IllegalStateException("Задайте PANORAMA_DB_PASSWORD в переменной окружения");
        }
        return DriverManager.getConnection(url(), user, password);
    }
}
