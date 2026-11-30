package com.volink.auth;

import com.volink.ApiTestSupport;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Week 3 rules through the real HTTP API and a real MySQL (docs/test-cases.md A-01..A-05, R-01..R-03). */
class AuthActivityIntegrationTest extends ApiTestSupport {
    @Test
    void signupStoresAGeneralMemberWithInterestsAndIgnoresARequestedAdminRole() throws Exception {
        String email = email();
        Map<String, Object> body = signupBody(email, "GENERAL", TODAY.minusYears(20));
        body.put("role", "ADMIN");
        body.put("interests", List.of("환경", "복지"));
        perform(post("/api/auth/signup"), body, null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USER")).andExpect(jsonPath("$.memberType").value("GENERAL"))
                .andExpect(jsonPath("$.interests.length()").value(2)).andExpect(jsonPath("$.password_hash").doesNotExist());
        Map<String, Object> row = jdbc.queryForMap("SELECT role, password_hash FROM users WHERE email = ?", email);
        assertThat(row.get("role")).isEqualTo("USER");
        assertThat((String) row.get("password_hash")).startsWith("$2").doesNotContain(PASSWORD);
    }

    @Test
    void underFourteenIsRefusedOnTheServerAndExactlyFourteenIsAccepted() throws Exception {
        String young = email();
        perform(post("/api/auth/signup"), signupBody(young, "GENERAL", TODAY.minusYears(14).plusDays(1)), null)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("UNDER_AGE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, young)).isZero();
        perform(post("/api/auth/signup"), signupBody(email(), "GENERAL", TODAY.minusYears(14)), null).andExpect(status().isCreated());
    }

    @Test
    void invalidSignupReturnsFieldErrorsAndDuplicateEmailIsAConflict() throws Exception {
        perform(post("/api/auth/signup"), Map.of(), null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(org.hamcrest.Matchers.hasItems(
                        "memberType", "name", "birthDate", "email", "password", "notice")));
        Map<String, Object> weak = signupBody(email(), "GENERAL", TODAY.minusYears(20));
        weak.put("password", "onlyletters");
        perform(post("/api/auth/signup"), weak, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"));
        String email = email();
        perform(post("/api/auth/signup"), signupBody(email, "GENERAL", TODAY.minusYears(20)), null).andExpect(status().isCreated());
        perform(post("/api/auth/signup"), signupBody(email.toUpperCase(), "GENERAL", TODAY.minusYears(20)), null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    void appInstitutionSignupKeepsTheProfileAndTheManagerIsToldTheReviewResult() throws Exception {
        String email = email();
        Map<String, Object> body = signupBody(email, "INSTITUTION", TODAY.minusYears(30));
        body.put("organizationType", "VOLUNTEER_CENTER");
        body.put("organizationAddress", "경기 양주시 부흥로 1533");
        body.put("vmsRegistered", true);
        body.put("vmsCode", "VMS-1234");
        // 기관 담당자: no birth date is asked or kept (2026-11-06); a personal member still needs one.
        body.remove("birthDate");
        perform(post("/api/auth/signup"), body, null).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT birth_date IS NULL FROM users WHERE email = ?", Boolean.class, email)).isTrue();
        Map<String, Object> personal = signupBody(email(), "GENERAL", TODAY.minusYears(30));
        personal.remove("birthDate");
        perform(post("/api/auth/signup"), personal, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'birthDate')]").exists());
        Map<String, Object> org = jdbc.queryForMap("SELECT o.id, o.org_type, o.address, o.vms_registered, o.vms_code FROM organizations o JOIN users u ON u.id = o.manager_user_id WHERE u.email = ?", email);
        assertThat(org.get("org_type")).isEqualTo("VOLUNTEER_CENTER");
        assertThat(org.get("address")).isEqualTo("경기 양주시 부흥로 1533");
        assertThat(org.get("vms_code")).isEqualTo("VMS-1234");
        long manager = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);

        String admin = token(admin());
        perform(get("/api/admin/organizations"), null, admin).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + org.get("id") + ")].orgType").value("VOLUNTEER_CENTER"))
                .andExpect(jsonPath("$[?(@.id == " + org.get("id") + ")].vmsCode").value("VMS-1234"));
        perform(post("/api/admin/organizations/" + org.get("id") + "/approve"), Map.of(), admin).andExpect(status().isNoContent());
        assertThat(jdbc.queryForList("SELECT title FROM notifications WHERE user_id = ? AND type = 'ORGANIZATION_REVIEW'", String.class, manager))
                .containsExactly("기관 확인이 끝났어요");

        // A refusal says why; an unknown type or a bad 수요처 number is refused at signup.
        String other = email();
        perform(post("/api/auth/signup"), signupBody(other, "INSTITUTION", TODAY.minusYears(30)), null).andExpect(status().isCreated());
        long otherOrg = jdbc.queryForObject("SELECT o.id FROM organizations o JOIN users u ON u.id = o.manager_user_id WHERE u.email = ?", Long.class, other);
        perform(post("/api/admin/organizations/" + otherOrg + "/reject"), Map.of("reason", "기관 연락처로 확인되지 않음"), admin).andExpect(status().isNoContent());
        assertThat(jdbc.queryForList("SELECT body FROM notifications n JOIN users u ON u.id = n.user_id WHERE u.email = ? AND n.type = 'ORGANIZATION_REVIEW'", String.class, other))
                .containsExactly("반려 사유: 기관 연락처로 확인되지 않음");
        Map<String, Object> bad = signupBody(email(), "INSTITUTION", TODAY.minusYears(30));
        bad.put("organizationType", "COMPANY");
        bad.put("vmsCode", "수요처 번호");
        perform(post("/api/auth/signup"), bad, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'organizationType')]").exists()).andExpect(jsonPath("$.fieldErrors[?(@.field == 'vmsCode')]").exists());
    }

    @Test
    void anAddressTheServerDoesNotHaveIsNotFoundNotForbidden() throws Exception {
        String member = token(member("GENERAL"));
        perform(put("/api/activities/1/no-such-feature"), Map.of(), member).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        perform(put("/api/activities/1/no-such-feature"), Map.of(), null).andExpect(status().isUnauthorized());
    }

    @Test
    void appLoginTabMustMatchTheAccountAndAWrongPasswordNeverRevealsTheType() throws Exception {
        String general = member("GENERAL");
        String institution = member("INSTITUTION");
        // Right tab: a session. Wrong tab with the right password: no token, a pointer to the other tab.
        perform(post("/api/auth/login"), Map.of("email", general, "password", PASSWORD, "memberType", "GENERAL"), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").isNotEmpty());
        perform(post("/api/auth/login"), Map.of("email", general, "password", PASSWORD, "memberType", "INSTITUTION"), null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MEMBER_TYPE_MISMATCH"))
                .andExpect(jsonPath("$.message").value("개인 회원 계정이에요. 개인회원 탭에서 로그인해 주세요."))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        perform(post("/api/auth/login"), Map.of("email", institution, "password", PASSWORD, "memberType", "GENERAL"), null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("기관 회원 계정이에요. 기관회원 탭에서 로그인해 주세요."));
        perform(post("/api/auth/login"), Map.of("email", institution, "password", PASSWORD, "memberType", "INSTITUTION"), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.memberType").value("INSTITUTION"))
                .andExpect(jsonPath("$.user.organization.status").value("PENDING"));
        // A wrong password answers the same on either tab: the type is never told before the password matches.
        perform(post("/api/auth/login"), Map.of("email", institution, "password", "wrongPass1", "memberType", "GENERAL"), null)
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        perform(post("/api/auth/login"), Map.of("email", "nobody-" + general, "password", "wrongPass1", "memberType", "INSTITUTION"), null)
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        perform(post("/api/auth/login"), Map.of("email", general, "password", PASSWORD, "memberType", "ADMIN"), null)
                .andExpect(status().isBadRequest());
        // The web sends no tab: unchanged.
        perform(post("/api/auth/login"), Map.of("email", institution, "password", PASSWORD), null).andExpect(status().isOk());
    }

    @Test
    void loginRefreshRotationAndLogoutWorkWithAnHttpOnlyCookie() throws Exception {
        String email = member("GENERAL");
        perform(post("/api/auth/login"), Map.of("email", email, "password", "wrongPass1"), null)
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        MvcResult login = perform(post("/api/auth/login"), Map.of("email", email, "password", PASSWORD), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.email").value(email)).andReturn();
        String setCookie = login.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie).contains("HttpOnly").contains("SameSite=Strict").contains("Path=/api/auth");
        String access = json.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
        mvc.perform(get("/api/me").header("Authorization", "Bearer " + access)).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));

        Cookie first = cookie(login);
        MvcResult refreshed = mvc.perform(post("/api/auth/refresh").cookie(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty()).andReturn();
        Cookie second = cookie(refreshed);
        // Rotation: once the new token is used, the first one is refused (V43: only while the new one is unused is it taken back).
        Cookie third = cookie(mvc.perform(post("/api/auth/refresh").cookie(second)).andExpect(status().isOk()).andReturn());
        mvc.perform(post("/api/auth/refresh").cookie(first)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/logout").cookie(third)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/refresh").cookie(third)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").cookie(second)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").header("Authorization", "Bearer not-a-token")).andExpect(status().isUnauthorized());
    }

    @Test
    void repeatedWrongPasswordsAreRateLimited() throws Exception {
        String email = member("GENERAL");
        for (int i = 0; i < 5; i++)
            perform(post("/api/auth/login"), Map.of("email", email, "password", "wrongPass1"), null).andExpect(status().isUnauthorized());
        perform(post("/api/auth/login"), Map.of("email", email, "password", PASSWORD), null)
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    @Test
    void activityCreationNeedsLoginAndReChecksEveryInputRuleOnTheServer() throws Exception {
        perform(post("/api/activities"), activity("공원 쓰레기 줍기 모임", "편한 신발을 신고 공원 산책로의 가벼운 쓰레기를 함께 줍습니다."), null)
                .andExpect(status().isUnauthorized());
        String token = token(member("GENERAL"));
        Map<String, Object> bad = activity("짧음", "짧은 소개");
        bad.put("capacity", 10); // 10 others + the organizer would be 11 people
        bad.put("durationMinutes", 20);
        bad.put("date", TODAY.toString());
        bad.put("time", "05:30");
        bad.put("safetyConfirmed", false);
        perform(post("/api/activities"), bad, token).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[*].field").value(org.hamcrest.Matchers.containsInAnyOrder(
                        "title", "date", "time", "capacity", "duration", "description", "safety")));
        // 2026-11-30: the description is optional (a short one is still refused, above).
        perform(post("/api/activities"), activity("소개 없는 공원 정리 모임", ""), token).andExpect(status().isCreated());
        Map<String, Object> late = activity("저녁 공원 정리 모임", "공원 산책로 주변의 가벼운 쓰레기를 함께 정리합니다.");
        late.put("time", "21:00");
        late.put("durationMinutes", 90);
        perform(post("/api/activities"), late, token).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].message").value("활동은 22:00 전에 끝나야 합니다."));
        // 1 other person (2 with the organizer) is the smallest activity.
        Map<String, Object> pair = activity("둘이서 하는 공원 정리", "공원 산책로 주변의 가벼운 쓰레기를 둘이서 함께 정리합니다.");
        pair.put("capacity", 1);
        perform(post("/api/activities"), pair, token).andExpect(status().isCreated());
    }

    @Test
    void lowRiskActivityIsPublishedAndBlockedActivityIsNeverSaved() throws Exception {
        String token = token(member("GENERAL"));
        String title = "공원 쓰레기 줍기 " + UUID.randomUUID().toString().substring(0, 6);
        long id = json.readTree(perform(post("/api/activities"), activity(title, "편한 신발을 신고 공원 산책로의 가벼운 쓰레기를 함께 줍습니다."), token)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.riskLevel").value("LOW"))
                .andExpect(jsonPath("$.status").value("RECRUITING")).andReturn().getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(get("/api/activities")).andExpect(jsonPath("$[?(@.id == " + id + ")].title").value(title));
        // The saved time must be exactly what the organizer typed (Korean local time), whatever the server's time zone is.
        mvc.perform(get("/api/activities/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.placeName").value("옥정중앙공원"))
                .andExpect(jsonPath("$.date").value(TODAY.plusDays(7).toString())).andExpect(jsonPath("$.startTime").value("10:00"))
                .andExpect(jsonPath("$.durationMinutes").value(90));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activity_logs WHERE activity_id = ? AND to_status = 'RECRUITING'", Integer.class, id)).isEqualTo(1);

        String blocked = "사다리 청소 " + UUID.randomUUID().toString().substring(0, 6);
        perform(post("/api/activities"), activity(blocked, "건물 외벽 창문을 사다리에 올라가서 함께 닦는 활동입니다."), token)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("ACTIVITY_BLOCKED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("사다리")));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM activities WHERE title = ?", Integer.class, blocked)).isZero();
    }

    @Test
    void reviewActivityStaysHiddenUntilAnAdminApprovesAndRejectionNeedsAReason() throws Exception {
        String token = token(member("GENERAL"));
        String admin = token(admin());
        long id = json.readTree(perform(post("/api/activities"), activity("어린이와 함께 걷는 산책", "동네 공원에서 어린이와 천천히 걸으며 이야기를 나눕니다."), token)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.riskLevel").value("REVIEW")).andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.riskReasons").value(org.hamcrest.Matchers.containsString("어린이")))
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(get("/api/activities")).andExpect(jsonPath("$[?(@.id == " + id + ")]").isEmpty());
        mvc.perform(get("/api/activities/" + id)).andExpect(status().isNotFound());
        mvc.perform(get("/api/activities/" + id).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/activities").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());

        mvc.perform(get("/api/admin/activities").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$[?(@.id == " + id + ")].riskReasons").exists());
        perform(post("/api/admin/activities/" + id + "/reject"), Map.of("reason", " "), admin).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("reason"));
        perform(post("/api/admin/activities/" + id + "/approve"), Map.of(), admin).andExpect(status().isNoContent());
        mvc.perform(get("/api/activities/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RECRUITING"));
        // The organizer is told (2026-11-08), once.
        mvc.perform(get("/api/me/notifications").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.items[0].type").value("ACTIVITY_REVIEW")).andExpect(jsonPath("$.items[0].title").value("모집글이 승인됐어요"))
                .andExpect(jsonPath("$.items[0].link").value("#/manage/" + id));
        perform(post("/api/admin/activities/" + id + "/approve"), Map.of(), admin).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE type = 'ACTIVITY_REVIEW' AND activity_id = ?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_actions WHERE target_type = 'ACTIVITY' AND target_id = ?", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void restrictedAccountsCannotCreateActivities() throws Exception {
        String email = member("GENERAL");
        String token = token(email);
        jdbc.update("UPDATE users SET status = 'RESTRICTED' WHERE email = ?", email);
        perform(post("/api/activities"), activity("공원 쓰레기 줍기 모임", "편한 신발을 신고 공원 산책로의 가벼운 쓰레기를 함께 줍습니다."), token)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_RESTRICTED"));
    }

    @Test
    void anActivityLongerThanThreeHoursIsRefusedByTheServer() throws Exception {
        // V45: the database guard is wider (12 hours); the 30~180 minute rule is checked here.
        Map<String, Object> long9 = activity("하루 종일 공원 정리 모임", "공원 산책로 주변의 가벼운 쓰레기를 함께 정리합니다.");
        long9.put("time", "10:00");
        long9.put("durationMinutes", 540);
        perform(post("/api/activities"), long9, token(member("GENERAL"))).andExpect(status().isBadRequest());
    }

    @Test
    void activitiesStartingAfterSunsetGoToReview() throws Exception {
        Map<String, Object> evening = activity("저녁 공원 정리 모임", "공원 산책로 주변의 가벼운 쓰레기를 함께 정리합니다.");
        evening.put("time", "19:30");
        evening.put("durationMinutes", 60);
        perform(post("/api/activities"), evening, token(member("GENERAL"))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.riskLevel").value("REVIEW"))
                .andExpect(jsonPath("$.riskReasons").value(org.hamcrest.Matchers.containsString("일몰")));
        // 2026-11-26: starting in daylight and ending after sunset is opened at once.
        Map<String, Object> afternoon = activity("오후 공원 정리 모임", "공원 산책로 주변의 가벼운 쓰레기를 함께 정리합니다.");
        afternoon.put("time", "16:00");
        afternoon.put("durationMinutes", 180);
        perform(post("/api/activities"), afternoon, token(member("GENERAL"))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.riskLevel").value("LOW"));
    }

    @Test
    void institutionActivityNeedsAnApprovedOrganization() throws Exception {
        String email = member("INSTITUTION");
        String token = token(email);
        mvc.perform(get("/api/me").header("Authorization", "Bearer " + token)).andExpect(jsonPath("$.organization.status").value("PENDING"));
        Map<String, Object> hosted = activity("기관과 함께하는 공원 정화", "기관 담당자와 함께 공원의 가벼운 쓰레기를 정리하는 활동입니다.");
        hosted.put("activityType", "INSTITUTION");
        perform(post("/api/activities"), hosted, token).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORGANIZATION_NOT_APPROVED"));

        String admin = token(admin());
        long organization = jdbc.queryForObject("SELECT o.id FROM organizations o JOIN users u ON u.id = o.manager_user_id WHERE u.email = ?", Long.class, email);
        perform(post("/api/admin/organizations/" + organization + "/reject"), Map.of(), admin).andExpect(status().isBadRequest());
        perform(post("/api/admin/organizations/" + organization + "/approve"), Map.of(), admin).andExpect(status().isNoContent());
        perform(post("/api/activities"), hosted, token).andExpect(status().isCreated())
                .andExpect(jsonPath("$.activityType").value("INSTITUTION")).andExpect(jsonPath("$.organizationName").value("예시 기관"));
        perform(post("/api/activities"), activity("관리자가 여는 공원 활동", "관리자는 활동을 개설할 수 없는지 확인하는 요청입니다."), admin)
                .andExpect(status().isForbidden());
    }

    private static Cookie cookie(MvcResult result) {
        String header = result.getResponse().getHeader("Set-Cookie");
        String value = header.substring(header.indexOf('=') + 1, header.indexOf(';'));
        return new Cookie(AuthController.REFRESH_COOKIE, value);
    }
}
