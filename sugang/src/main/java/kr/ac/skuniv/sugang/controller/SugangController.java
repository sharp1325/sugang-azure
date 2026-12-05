package kr.ac.skuniv.sugang.controller;

import kr.ac.skuniv.sugang.service.SugangService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SugangController {

    private final SugangService sugangService;

    @GetMapping("/queue/{studentId}")
    public Map<String, Object> queue(@PathVariable String studentId) {
        return sugangService.checkQueue(studentId);
    }

    @GetMapping("/courses")
    public List> courses() {
        return sugangService.getAllCourses();
    }

    @PostMapping("/apply")
    public Map<String, String> apply(@RequestParam String studentId, @RequestParam Long courseId) {
        return Map.of("result", sugangService.apply(studentId, courseId));
    }

    @PostMapping("/cancel")
    public Map<String, String> cancel(@RequestParam String studentId, @RequestParam Long courseId) {
        sugangService.cancel(studentId, courseId);
        return Map.of("result", "CANCELED");
    }

    @GetMapping("/timetable/{studentId}")
    public Map<Object, Object> timetable(@PathVariable String studentId) {
        return sugangService.getTimetable(studentId);
    }

    @PostMapping("/reset")
    public Map<String, String> reset(@RequestParam Long courseId, @RequestParam int capacity) {
        sugangService.resetCourseStock(courseId, capacity);
        return Map.of("result", "RESET_OK");
    }
}
