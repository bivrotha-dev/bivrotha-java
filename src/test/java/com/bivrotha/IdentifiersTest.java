package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** The vectors of sdk/conformance.d/dx-sdk-helpers.json `identifierHelpers`. */
class IdentifiersTest {
    @SuppressWarnings("unchecked")
    static List<String> strings(Object o) {
        return o == null ? new ArrayList<>() : (List<String>) o;
    }


    @SuppressWarnings("unchecked")
    @TestFactory
    List<DynamicTest> conformance() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) ConformanceTest.section("identifierHelpers").get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                Object in = c.get("input");
                String code = (String) c.get("defaultCallingCode");
                String fn = (String) c.get("fn");
                Object got;
                if (fn.equals("normalizeEmail")) got = Identifiers.normalizeEmail((String) in);
                else if (fn.equals("normalizePhone")) got = Identifiers.normalizePhone((String) in, code);
                else if (fn.equals("hashIdentifier")) got = Identifiers.hashIdentifier((String) c.get("kind"), (String) in, code);
                else got = Identifiers.scrubPii(in, strings(c.get("allow")), strings(c.get("deny")));
                assertEquals(c.get("expect"), got);
            }));
        }
        return tests;
    }
}
