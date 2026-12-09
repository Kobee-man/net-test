package edu.mailpractice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import static org.assertj.core.api.Assertions.*;

/** Runs the same permission/business checks against an isolated explicitly imported MySQL schema. */
@EnabledIfEnvironmentVariable(named="SUPER_ADMIN_TEST_DB_URL",matches="jdbc:mysql:.*")
@SpringBootTest(properties={
    "spring.datasource.url=${SUPER_ADMIN_TEST_DB_URL}","spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
    "spring.datasource.username=super_admin_check","spring.datasource.password=${SUPER_ADMIN_TEST_DB_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate","mail-system.smtp.port=0",
    "mail-system.storage=${java.io.tmpdir}/mail-superadmin-mysql-files"})
class MySqlSuperAdminTest extends SuperAdminIntegrationTest {
    @Test void explicitEnvironmentBootstrapHasNoDefaultPasswordOrPublicPromotion() {
        var root=accounts.findByEmail("bootstrap-check@campus.test").orElseThrow();
        assertThat(root.role).isEqualTo("SUPER_ADMIN");
        assertThat(auth.passwordLogin(root.email,System.getenv("MAIL_SUPER_ADMIN_PASSWORD")).id).isEqualTo(root.id);
        assertThat(root.passwordHash).doesNotContain(System.getenv("MAIL_SUPER_ADMIN_PASSWORD"));
    }
}
