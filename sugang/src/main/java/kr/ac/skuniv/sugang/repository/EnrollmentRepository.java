package kr.ac.skuniv.sugang.repository;

import kr.ac.skuniv.sugang.domain.Enrollment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface EnrollmentRepository extends JpaRepository<Enrollment, Long> {
    @Transactional
    void deleteByStudentIdAndCourseId(String studentId, Long courseId);
}
