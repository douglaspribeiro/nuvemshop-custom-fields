package br.com.nuvemcustomfields.backoffice;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OperatorPasswordsTest {
    @Test
    void rejectsDefaultShortAndCommonPasswords() {
        for (String password : new String[]{"admin", "adminadminadmin", "123456789012345", "X".repeat(257)}) {
            assertThatThrownBy(() -> OperatorPasswords.hash("nome.operador", password))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void independentlySaltsAndVerifiesPassphrases() {
        String password = "Chá das 17!; janela azul";
        String first = OperatorPasswords.hash("nome.operador", password);
        assertThat(first).isNotEqualTo(OperatorPasswords.hash("nome.operador", password));
        assertThat(OperatorPasswords.matches(password, first)).isTrue();
        assertThat(OperatorPasswords.matches("outra senha longa", first)).isFalse();
        assertThat(OperatorPasswords.matches(password, null)).isFalse();
    }
}
