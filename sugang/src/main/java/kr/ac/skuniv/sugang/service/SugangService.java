package kr.ac.skuniv.sugang.service;

import jakarta.annotation.PostConstruct;
import kr.ac.skuniv.sugang.entity.Course;
import kr.ac.skuniv.sugang.entity.Enrollment;
import kr.ac.skuniv.sugang.repository.CourseRepository;
import kr.ac.skuniv.sugang.repository.EnrollmentRepository;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SugangService {

    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final StringRedisTemplate redisTemplate;

    public SugangService(CourseRepository courseRepository,
                         EnrollmentRepository enrollmentRepository,
                         StringRedisTemplate redisTemplate) {
        this.courseRepository = courseRepository;
        this.enrollmentRepository = enrollmentRepository;
        this.redisTemplate = redisTemplate;
    }

    // 모든 키에 동일한 해시 태그 {sugang}을 붙여 OSSCluster CROSSSLOT 오류 방지
    private String stockKey(Long courseId) {
        return "{sugang}:course:" + courseId + ":stock";
    }

    private String timeKey(Long courseId) {
        return "{sugang}:course:" + courseId + ":time";
    }

    private String studentCoursesKey(String studentId) {
        return "{sugang}:student:" + studentId + ":courses";
    }

    private String studentTimesKey(String studentId) {
        return "{sugang}:student:" + studentId + ":times";
    }

    private String queueKey() {
        return "{sugang}:queue";
    }

    @PostConstruct
    public void initSampleCourses() {
        if (courseRepository.count() == 0) {
            courseRepository.save(new Course("CE301", "운영체제", "김교수", "월1,2", 30));
            courseRepository.save(new Course("CE302", "클라우드컴퓨팅", "이교수", "월21,22", 25));
            courseRepository.save(new Course("CE303", "알고리즘", "박교수", "화23,24", 30));
            courseRepository.save(new Course("CE304", "데이터베이스", "최교수", "수5,6", 20));
        }

        List<Course> courses = courseRepository.findAll();
        for (Course course : courses) {
            redisTemplate.opsForValue().setIfAbsent(stockKey(course.getId()), String.valueOf(course.getCapacity()));
            redisTemplate.opsForValue().set(timeKey(course.getId()), course.getClassTime());
        }
    }

    public List> getAllCoursesWithStock() {
        List<Course> courses = courseRepository.findAll();
        List> result = new ArrayList<>();

        for (Course course : courses) {
            String stockStr = redisTemplate.opsForValue().get(stockKey(course.getId()));
            int remaining = (stockStr != null) ? Integer.parseInt(stockStr) : course.getCapacity();

            Map<String, Object> item = new HashMap<>();
            item.put("id", course.getId());
            item.put("code", course.getCode());
            item.put("name", course.getName());
            item.put("professor", course.getProfessor());
            item.put("classTime", course.getClassTime());
            item.put("capacity", course.getCapacity());
            item.put("remaining", remaining);
            result.add(item);
        }
        return result;
    }

    public Map<String, Object> enterQueue(String studentId) {
        redisTemplate.opsForZSet().add(queueKey(), studentId, System.currentTimeMillis());
        Long rank = redisTemplate.opsForZSet().rank(queueKey(), studentId);

        Map<String, Object> response = new HashMap<>();
        response.put("status", "ALLOWED");
        response.put("rank", (rank != null) ? rank + 1 : 1);
        return response;
    }

    public Map<String, Object> applyCourse(String studentId, Long courseId) {
        Course course = courseRepository.findById(courseId).orElse(null);
        Map<String, Object> response = new HashMap<>();

        if (course == null) {
            response.put("result", "NOT_FOUND");
            return response;
        }

        String luaScript =
                "if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then " +
                "    return 'ALREADY_APPLIED' " +
                "end " +
                "if redis.call('SISMEMBER', KEYS[3], ARGV[2]) == 1 then " +
                "    return 'TIME_CONFLICT' " +
                "end " +
                "local stock = tonumber(redis.call('GET', KEYS[1])) " +
                "if not stock or stock <= 0 then " +
                "    return 'FULL' " +
                "end " +
                "redis.call('DECR', KEYS[1]) " +
                "redis.call('SADD', KEYS[2], ARGV[1]) " +
                "redis.call('SADD', KEYS[3], ARGV[2]) " +
                "return 'SUCCESS'";

        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setScriptText(luaScript);
        script.setResultType(String.class);

        List<String> keys = Arrays.asList(
                stockKey(courseId),
                studentCoursesKey(studentId),
                studentTimesKey(studentId)
        );

        String applyResult = redisTemplate.execute(
                script,
                keys,
                String.valueOf(courseId),
                course.getClassTime()
        );

        if ("SUCCESS".equals(applyResult)) {
            enrollmentRepository.save(new Enrollment(studentId, course));
        }

        response.put("result", applyResult);
        return response;
    }

    public List> getStudentTimetable(String studentId) {
        Set<String> courseIds = redisTemplate.opsForSet().members(studentCoursesKey(studentId));
        List> timetable = new ArrayList<>();

        if (courseIds != null) {
            for (String idStr : courseIds) {
                Long id = Long.parseLong(idStr);
                courseRepository.findById(id).ifPresent(course -> {
                    Map<String, Object> item = new HashMap<>();
                    item.put("id", course.getId());
                    item.put("code", course.getCode());
                    item.put("name", course.getName());
                    item.put("professor", course.getProfessor());
                    item.put("classTime", course.getClassTime());
                    timetable.add(item);
                });
            }
        }
        return timetable;
    }

    @Transactional
    public Map<String, Object> resetCourse(Long courseId, int capacity) {
        Course course = courseRepository.findById(courseId).orElseThrow();
        course.setCapacity(capacity);
        courseRepository.save(course);

        enrollmentRepository.deleteAll();

        Set<String> allKeys = redisTemplate.keys("{sugang}:*");
        if (allKeys != null && !allKeys.isEmpty()) {
            redisTemplate.delete(allKeys);
        }

        List<Course> courses = courseRepository.findAll();
        for (Course c : courses) {
            redisTemplate.opsForValue().set(stockKey(c.getId()), String.valueOf(c.getCapacity()));
            redisTemplate.opsForValue().set(timeKey(c.getId()), c.getClassTime());
        }

        Map<String, Object> response = new HashMap<>();
        response.put("status", "RESET_OK");
        response.put("courseId", courseId);
        response.put("capacity", capacity);
        return response;
    }
}
