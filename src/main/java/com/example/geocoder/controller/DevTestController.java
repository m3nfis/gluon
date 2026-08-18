package com.example.geocoder.controller;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@Profile({"dev", "staging", "default"})
public class DevTestController {

    @GetMapping("/dev/test")
    public String testPage() {
        return "forward:/dev-test.html";
    }
}
