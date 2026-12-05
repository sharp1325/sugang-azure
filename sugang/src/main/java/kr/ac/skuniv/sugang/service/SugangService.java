package kr.ac.skuniv.sugang.service;

import jakarta.annotation.PostConstruct;
import kr.ac.skuniv.sugang.domain.Course;
import kr.ac.skuniv.sugang.domain.Enrollment;
import kr.ac.skuniv.sugang.repository.CourseRepository;
import kr.ac.skuniv.sugang.repository.EnrollmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class SugangService {

    private final StringRedisTemplate redisTemplate;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;

    private static final String WAITING_KEY = "{sugang}:queue:waiting";
    private static final String ACTIVE_KEY = "{sugang}:queue:active";

    private static final String APPLY_LUA =
            "if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then return -1 end " +
            "if redis.call('SISMEMBER', KEYS[3], ARGV[2]) == 1 then return -2 end " +
            "local stock = tonumber(redis.call('GET', KEYS[2])) " +
            "if (not stock) or stock <= 0 then return 0 end " +
            "redis.call('DECR', KEYS[2]) " +
            "redis.call('SADD', KEYS[1], ARGV[1]) " +
            "redis.call('SADD', KEYS[3], ARGV[2]) " +
            "redis.call('HSET', KEYS[4], ARGV[3], ARGV[4]) " +
            "return 1";

    @PostConstruct
    @Transactional
    public void initSampleCourses() {
        List<Course> existing = courseRepository.findAll();
        boolean hasOldCourses = existing.stream()
                .anyMatch(c -> c.getCode() != null && c.getCode().startsWith("CS"));

        if (hasOldCourses) {
            for (Course old : existing) {
                Set<String> students = redisTemplate.opsForSet().members("{sugang}:course:" + old.getId() + ":students");
                if (students != null) {
                    for (String s : students) {
                        redisTemplate.delete("{sugang}:student:" + s + ":timeslots");
                        redisTemplate.delete("{sugang}:student:" + s + ":timetable");
                    }
                }
                redisTemplate.delete("{sugang}:course:" + old.getId() + ":students");
                redisTemplate.delete("{sugang}:course:" + old.getId() + ":stock");
            }
            enrollmentRepository.deleteAll();
            courseRepository.deleteAll();
            existing = List.of();
        }

        if (existing.isEmpty()) {
            List<Course> samples = List.of(
                    Course.builder().code("CE3001").name("운영체제").professor("김교수").timeSlot("월1,2").maxCapacity(30).build(),
                    Course.builder().code("CE3002").name("클라우드컴퓨팅").professor("이교수").timeSlot("월21,22").maxCapacity(25).build(),
                    Course.builder().code("CE3003").name("알고리즘").professor("박교수").timeSlot("화5,6").maxCapacity(30).build(),
                    Course.builder().code("CE3004").name("데이터베이스").professor("최교수").timeSlot("수23,24").maxCapacity(20).build()
            );
            courseRepository.saveAll(samples);
        }

        for (Course c : courseRepository.findAll()) {
            redisTemplate.opsForValue().setIfAbsent("{sugang}:course:" + c.getId() + ":stock", String.valueOf(c.getMaxCapacity()));
        }
    }

    public Map<String, Object> checkQueue(String studentId) {
        if (Boolean.TRUE.equals(redisTemplate.opsForSet().isMember(ACTIVE_KEY, studentId))) {
            return Map.of("status", "ACTIVE", "rank", 0);
        }
        redisTemplate.opsForZSet().addIfAbsent(WAITING_KEY, studentId, System.currentTimeMillis());
        Long rank = redisTemplate.opsForZSet().rank(WAITING_KEY, studentId);
        return Map.of("status", "WAITING", "rank", rank != null ? rank + 1 : 1);
    }

    @Scheduled(fixedDelay = 1000)
    public void popQueue() {
        Set<String> users = redisTemplate.opsForZSet().range(WAITING_KEY, 0, 49);
        if (users != null && !users.isEmpty()) {
            for (String u : users) {
                redisTemplate.opsForZSet().remove(WAITING_KEY, u);
                redisTemplate.opsForSet().add(ACTIVE_KEY, u);
            }
        }
    }

    public List> getAllCourses() {
        List> result = new ArrayList<>();
        for (Course c : courseRepository.findAll()) {
            String stockStr = redisTemplate.opsForValue().get("{sugang}:course:" + c.getId() + ":stock");
            int remain = stockStr != null ? Integer.parseInt(stockStr) : c.getMaxCapacity();
            Map<String, Object> item = new HashMap<>();
            item.put("id", c.getId());
            item.put("code", c.getCode());
            item.put("name", c.getName());
            item.put("professor", c.getProfessor());
            item.put("timeSlot", c.getTimeSlot());
            item.put("maxCapacity", c.getMaxCapacity());
            item.put("remain", remain);
            result.add(item);
        }
        return result;
    }

    public String apply(String studentId, Long courseId) {
        try {
            Course course = courseRepository.findById(courseId).orElseThrow();
            String info = course.getName() + " (" + course.getTimeSlot() + ")";
            List<String> keys = Arrays.asList(
                    "{sugang}:course:" + courseId + ":students",
                    "{sugang}:course:" + courseId + ":stock",
                    "{sugang}:student:" + studentId + ":timeslots",
                    "{sugang}:student:" + studentId + ":timetable"
            );
            Long res = redisTemplate.execute(new DefaultRedisScript<>(APPLY_LUA, Long.class),
                    keys, studentId, course.getTimeSlot(), String.valueOf(courseId), info);

            if (res != null && res == 1L) {
                enrollmentRepository.save(Enrollment.builder()
                        .studentId(studentId).courseId(courseId).courseName(course.getName())
                        .timeSlot(course.getTimeSlot()).appliedAt(LocalDateTime.now()).build());
                return "SUCCESS";
            }
            if (res == null) return "ERROR_NULL";
            return switch (res.intValue()) {
                case 0 -> "FULL";
                case -1 -> "ALREADY_APPLIED";
                case -2 -> "TIME_CONFLICT";
                default -> "ERROR_" + res;
            };
        } catch (Exception e) {
            Throwable root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            return "ERR: " + root.getClass().getSimpleName() + " - " + root.getMessage();
        }
    }

    @Transactional
    public void cancel(String studentId, Long courseId) {
        Course course = courseRepository.findById(courseId).orElseThrow();
        Long removed = redisTemplate.opsForSet().remove("{sugang}:course:" + courseId + ":students", studentId);
        if (removed != null && removed > 0) {
            redisTemplate.opsForValue().increment("{sugang}:course:" + courseId + ":stock");
            redisTemplate.opsForSet().remove("{sugang}:student:" + studentId + ":timeslots", course.getTimeSlot());
            redisTemplate.opsForHash().delete("{sugang}:student:" + studentId + ":timetable", String.valueOf(courseId));
            enrollmentRepository.deleteByStudentIdAndCourseId(studentId, courseId);
        }
    }

    public Map<Object, Object> getTimetable(String studentId) {
        return redisTemplate.opsForHash().entries("{sugang}:student:" + studentId + ":timetable");
    }

    @Transactional
    public void resetCourseStock(Long courseId, int capacity) {
        Set<String> students = redisTemplate.opsForSet().members("{sugang}:course:" + courseId + ":students");
        if (students != null) {
            for (String s : students) {
                redisTemplate.delete("{sugang}:student:" + s + ":timeslots");
                redisTemplate.delete("{sugang}:student:" + s + ":timetable");
            }
        }
        redisTemplate.delete("{sugang}:course:" + courseId + ":students");
        redisTemplate.opsForValue().set("{sugang}:course:" + courseId + ":stock", String.valueOf(capacity));
        enrollmentRepository.deleteAll();
    }
}
