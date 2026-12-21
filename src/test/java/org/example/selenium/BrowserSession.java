package org.example.selenium;

import org.example.scan.AppDeepLinks;
import org.openqa.selenium.WebDriver;

import java.util.ArrayList;
import java.util.List;

/** One browser plus everything captured while loading the target page. Shared by the test classes of one <test>. */
final class BrowserSession {
    final WebDriver driver;
    final boolean mobile;
    final NetworkLog network = new NetworkLog();
    final List<String> consoleErrors = new ArrayList<>();
    List<AppDeepLinks.Rule> deepLinks = List.of();
    String pageUrl;
    String title;
    int mainStatus = -1;

    BrowserSession(WebDriver driver, boolean mobile) {
        this.driver = driver;
        this.mobile = mobile;
    }
}
