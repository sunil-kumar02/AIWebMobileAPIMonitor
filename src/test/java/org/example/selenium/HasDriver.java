package org.example.selenium;

import org.openqa.selenium.WebDriver;

/** Implemented by test classes that own a browser or Appium driver, so failures can be screenshotted. */
interface HasDriver {
    WebDriver driver();

    String shotKey();
}
