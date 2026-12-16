
package fstr.mock.flash_commerce.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Enforces the dependency boundaries of Clean and Hexagonal Architecture.
 *
 * Rules are verified against compiled production bytecode without starting
 * the Spring context or connecting to external infrastructure.
 */
class ArchitectureTest {

    private static final String ROOT = "fstr.mock.flash_commerce";

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(ROOT);

    @Test
    void domainMustNotDependOnFrameworksOrOuterLayers() {
        // Domain contains business rules and must remain independent
        // of application orchestration and infrastructure technologies.
        noClasses()
                .that().resideInAPackage(ROOT + "..domain..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + "..application..",
                        ROOT + "..infrastructure..",
                        "org.springframework..",
                        "jakarta.persistence..",
                        "org.hibernate..",
                        "org.apache.kafka..",
                        "io.lettuce..",
                        "redis.clients..",
                        "com.github.benmanes.caffeine..",
                        "io.github.resilience4j.."
                )
                .check(PRODUCTION);
    }

    @Test
    void applicationMustNotDependOnInfrastructure() {
        // Application orchestrates use cases through ports.
        // Spring transaction management is intentionally permitted.
        noClasses()
                .that().resideInAPackage(ROOT + "..application..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + "..infrastructure..",
                        "jakarta.persistence..",
                        "org.hibernate..",
                        "org.springframework.data.jpa..",
                        "org.springframework.jdbc..",
                        "org.springframework.data.redis..",
                        "org.springframework.kafka..",
                        "org.apache.kafka..",
                        "io.lettuce..",
                        "redis.clients..",
                        "com.github.benmanes.caffeine..",
                        "io.github.resilience4j.."
                )
                .check(PRODUCTION);
    }

    @Test
    void portsMustNotDependOnAdapters() {
        // Ports define contracts owned by the application layer.
        // Concrete adapters must depend on ports, not the reverse.
        noClasses()
                .that().resideInAPackage(ROOT + "..port..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + "..infrastructure..",
                        ROOT + "..service..",
                        "org.springframework..",
                        "jakarta.persistence..",
                        "org.hibernate..",
                        "org.apache.kafka..",
                        "io.github.resilience4j.."
                )
                .check(PRODUCTION);
    }
}
