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
    private static final int MAX_CREDITS = 20;

    // KEYS: [1]students, [2]stock, [3]timeslots, [4]timetable, [5]credits
    // ARGV: [1]studentId, [2]courseId, [3]info, [4]credit, [5]maxCredits, [6..N]slots
    private static final String APPLY_LUA =
            "if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then return -1 end " +
            "for i = 6, #ARGV do " +
            "  if redis.call('SISMEMBER', KEYS[3], ARGV[i]) == 1 then return -2 end " +
            "end " +
            "local curCredits = tonumber(redis.call('GET', KEYS[5])) or 0 " +
            "local addCredits = tonumber(ARGV[4]) " +
            "local maxCredits = tonumber(ARGV[5]) " +
            "if (curCredits + addCredits) > maxCredits then return -3 end " +
            "local stock = tonumber(redis.call('GET', KEYS[2])) " +
            "if (not stock) or stock <= 0 then return 0 end " +
            "redis.call('DECR', KEYS[2]) " +
            "redis.call('INCRBY', KEYS[5], addCredits) " +
            "redis.call('SADD', KEYS[1], ARGV[1]) " +
            "for i = 6, #ARGV do " +
            "  redis.call('SADD', KEYS[3], ARGV[i]) " +
            "end " +
            "redis.call('HSET', KEYS[4], ARGV[2], ARGV[3]) " +
            "return 1";

    @PostConstruct
    @Transactional
    public void initSampleCourses() {
        List<Course> existing = courseRepository.findAll();
        boolean needsReset = existing.size() < 20
                || existing.stream().anyMatch(c -> c.getCode() != null && c.getCode().startsWith("CS"))
                || existing.stream().anyMatch(c -> "CE3010".equals(c.getCode()) && "화7,8".equals(c.getTimeSlot()))
                || existing.stream().anyMatch(c -> c.getCredit() <= 0);

        if (needsReset && !existing.isEmpty()) {
            for (Course old : existing) {
                Set<String> students = redisTemplate.opsForSet().members("{sugang}:course:" + old.getId() + ":students");
                if (students != null) {
                    for (String s : students) {
                        redisTemplate.delete("{sugang}:student:" + s + ":timeslots");
                        redisTemplate.delete("{sugang}:student:" + s + ":timetable");
                        redisTemplate.delete("{sugang}:student:" + s + ":credits");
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
                    Course.builder().code("CE3001").name("운영체제").professor("김교수").timeSlot("월1,2").maxCapacity(30).credit(3).build(),
                    Course.builder().code("CE3002").name("클라우드컴퓨팅").professor("이교수").timeSlot("월3,4").maxCapacity(25).credit(3).build(),
                    Course.builder().code("CE3003").name("알고리즘").professor("박교수").timeSlot("화5,6").maxCapacity(30).credit(3).build(),
                    Course.builder().code("CE3004").name("데이터베이스").professor("최교수").timeSlot("수23,24").maxCapacity(20).credit(3).build(),
                    Course.builder().code("CE3005").name("컴퓨터네트워크").professor("정교수").timeSlot("월2,3").maxCapacity(30).credit(3).build(),
                    Course.builder().code("CE3006").name("리눅스시스템프로그래밍").professor("강교수").timeSlot("화1,2").maxCapacity(25).credit(3).build(),
                    Course.builder().code("CE3007").name("모바일프로그래밍").professor("조교수").timeSlot("수1,2").maxCapacity(25).credit(3).build(),
                    Course.builder().code("CE3008").name("웹프로그래밍").professor("윤교수").timeSlot("목3,4").maxCapacity(35).credit(3).build(),
                    Course.builder().code("CE3009").name("소프트웨어공학").professor("장교수").timeSlot("월1,2").maxCapacity(30).credit(3).build(),
                    Course.builder().code("CE3010").name("인공지능개론").professor("임교수").timeSlot("화5,6").maxCapacity(40).credit(3).build(),
                    Course.builder().code("CE3011").name("컴퓨터구조").professor("한교수").timeSlot("목3,4").maxCapacity(30).credit(3).build(),
                    Course.builder().code("CE3012").name("자료구조").professor("오교수").timeSlot("금3,4").maxCapacity(35).credit(3).build(),
                    Course.builder().code("CE3013").name("정보보안").professor("서교수").timeSlot("수5,6").maxCapacity(25).credit(3).build(),
                    Course.builder().code("CE3014").name("분산시스템").professor("신교수").timeSlot("수6,7").maxCapacity(20).credit(3).build(),
                    Course.builder().code("CE3015").name("데이터마이닝").professor("권교수").timeSlot("금4,5").maxCapacity(30).credit(3).build(),
                    Course.builder().code("CE3016").name("컴파일러").professor("황교수").timeSlot("월1,2").maxCapacity(20).credit(3).build(),
                    Course.builder().code("CE3017").name("임베디드시스템").professor("안교수").timeSlot("수1,2").maxCapacity(20).credit(3).build(),
                    Course.builder().code("CE3018").name("기계학습").professor("송교수").timeSlot("화6,7").maxCapacity(35).credit(3).build(),
                    Course.builder().code("CE3019").name("클라우드보안").professor("전교수").timeSlot("금5,6").maxCapacity(15).credit(3).build(),
                    Course.builder().code("CE3020").name("졸업프로젝트특강").professor("홍교수").timeSlot("금7,8").maxCapacity(2).credit(2).build()
            );
            courseRepository.saveAll(samples);
        }

        for (Course c : courseRepository.findAll()) {
            redisTemplate.opsForValue().setIfAbsent("{sugang}:course:" + c.getId() + ":stock", String.valueOf(c.getMaxCapacity()));
        }
    }

    private List<String> expandSlots(String timeSlot) {
        if (timeSlot == null || timeSlot.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        String currentDay = "";
        for (String token : timeSlot.split(",")) {
            String t = token.trim();
            if (t.isEmpty()) continue;
            if (!Character.isDigit(t.charAt(0))) {
                currentDay = t.replaceAll("[0-9]", "");
                result.add(t);
            } else {
                result.add(currentDay + t);
            }
        }
        return result;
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
            item.put("credit", c.getCredit());
            item.put("maxCapacity", c.getMaxCapacity());
            item.put("remain", remain);
            result.add(item);
        }
        return result;
    }

    public String apply(String studentId, Long courseId) {
        try {
            Course course = courseRepository.findById(courseId).orElseThrow();
            String info = course.getName() + " (" + course.getTimeSlot() + ", " + course.getCredit() + "학점)";
            List<String> keys = Arrays.asList(
                    "{sugang}:course:" + courseId + ":students",
                    "{sugang}:course:" + courseId + ":stock",
                    "{sugang}:student:" + studentId + ":timeslots",
                    "{sugang}:student:" + studentId + ":timetable",
                    "{sugang}:student:" + studentId + ":credits"
            );

            List<String> args = new ArrayList<>();
            args.add(studentId);
            args.add(String.valueOf(courseId));
            args.add(info);
            args.add(String.valueOf(course.getCredit()));
            args.add(String.valueOf(MAX_CREDITS));
            args.addAll(expandSlots(course.getTimeSlot()));

            Long res = redisTemplate.execute(
                    new DefaultRedisScript<>(APPLY_LUA, Long.class),
                    keys,
                    args.toArray()
            );

            if (res != null && res == 1L) {
                enrollmentRepository.save(Enrollment.builder()
                        .studentId(studentId).courseId(courseId).courseName(course.getName())
                        .timeSlot(course.getTimeSlot()).appliedAt(LocalDateTime.now()).build());
                return "수강신청이 완료되었습니다.";
            }
            if (res == null) return "서버 응답 오류가 발생했습니다.";
            return switch (res.intValue()) {
                case 0 -> "수강 정원이 마감되었습니다.";
                case -1 -> "이미 신청한 과목입니다.";
                case -2 -> "기존 시간표와 강의시간이 중복됩니다.";
                case -3 -> "최대 수강 가능 학점(20학점)을 초과할 수 없습니다.";
                default -> "신청 처리 중 오류가 발생했습니다.";
            };
        } catch (Exception e) {
            Throwable root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            return "오류 발생: " + root.getMessage();
        }
    }

    @Transactional
    public void cancel(String studentId, Long courseId) {
        Course course = courseRepository.findById(courseId).orElseThrow();
        Long removed = redisTemplate.opsForSet().remove("{sugang}:course:" + courseId + ":students", studentId);
        if (removed != null && removed > 0) {
            redisTemplate.opsForValue().increment("{sugang}:course:" + courseId + ":stock");
            redisTemplate.opsForValue().decrement("{sugang}:student:" + studentId + ":credits", course.getCredit());
            for (String slot : expandSlots(course.getTimeSlot())) {
                redisTemplate.opsForSet().remove("{sugang}:student:" + studentId + ":timeslots", slot);
            }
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
                redisTemplate.delete("{sugang}:student:" + s + ":credits");
            }
        }
        redisTemplate.delete("{sugang}:course:" + courseId + ":students");
        redisTemplate.opsForValue().set("{sugang}:course:" + courseId + ":stock", String.valueOf(capacity));
        enrollmentRepository.deleteAll();
    }
}
