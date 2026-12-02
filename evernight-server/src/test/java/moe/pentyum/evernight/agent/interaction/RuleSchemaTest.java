package moe.pentyum.evernight.agent.interaction;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RuleSchemaTest {
    @Test void resolveDefaultsAliasesDependenciesAndIndependentSnapshots() {
        var schema=new RuleSchema<Object>(List.of(RuleSchema.Field.flag("enabled",false),
                RuleSchema.Field.flag("child",true,"enabled","oldChild"),
                RuleSchema.Field.choice("mode","fixed",List.of("fixed","free"))));
        var values=schema.snapshot(Map.of("mode","free","oldChild",true,"obsolete",1));
        assertFalse(values.applicable("child"));
        assertFalse(values.enabled("child"));
        assertTrue(values.with("enabled",true).enabled("child"));
        assertFalse(values.enabled("enabled"));
        assertFalse(schema.snapshot(Map.of("enabled",true,"child",false,"oldChild",true)).enabled("child"));
        assertEquals("free",values.values().get("mode"));
        assertThrows(UnsupportedOperationException.class,()->values.values().put("child",true));
        assertThrows(IllegalArgumentException.class,()->schema.snapshot(Map.of("mode","other")));
        assertThrows(IllegalArgumentException.class,()->new RuleSchema<>(List.of(RuleSchema.Field.flag("x",false,"x",null))));
    }
}
