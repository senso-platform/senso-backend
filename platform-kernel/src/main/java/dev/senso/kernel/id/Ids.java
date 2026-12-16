package dev.senso.kernel.id;

import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import java.util.UUID;

/**
 * Единая точка генерации идентификаторов: UUID v7, создаётся в приложении (AGENTS.md §4).
 *
 * <p>Исключение из правила «время берём только из {@link java.time.Clock}»: UUID v7 содержит метку времени
 * (RFC 9562, §5.7), и генератор берёт её из системных часов. Так и задумано — идентификатору нужно реальное
 * время создания, а не подменяемое в тестах. В тестах, где время зафиксировано, используйте явные значения,
 * а не {@code newId()}.
 */
public final class Ids {

    private static final TimeBasedEpochGenerator GENERATOR = Generators.timeBasedEpochGenerator();

    private Ids() {}

    public static UUID newId() {
        return GENERATOR.generate();
    }
}
