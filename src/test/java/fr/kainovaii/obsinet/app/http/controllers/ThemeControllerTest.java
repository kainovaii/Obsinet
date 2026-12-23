package fr.kainovaii.obsinet.app.http.controllers;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ThemeControllerTest
{
    @Test
    void onlyComesBackToThisSite()
    {
        assertEquals("/", ThemeController.safe("/"));
        assertEquals("/clients/3", ThemeController.safe("/clients/3"));
        assertEquals("/prefixes?block=1&slot=2", ThemeController.safe("/prefixes?block=1&slot=2"));
        for (String bad : new String[] {null, "", "//evil.test", "/\\evil.test", "https://evil.test", "/a\r\nSet-Cookie: x=1", "javascript:alert(1)"}) {
            assertEquals("/", ThemeController.safe(bad));
        }
    }
}
