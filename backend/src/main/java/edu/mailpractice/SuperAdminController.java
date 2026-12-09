package edu.mailpractice;

import edu.mailpractice.Domain.Account;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/super-admin")
public class SuperAdminController {
    private final SuperAdminService service;
    public SuperAdminController(SuperAdminService service) { this.service=service; }
    public record Ban(@NotNull Boolean banned, @NotBlank @Size(max=300) String reason) {}
    public record Restore(@NotBlank @Size(max=300) String reason) {}
    @GetMapping("/overview") public Object overview(@RequestAttribute Account account, @RequestParam(defaultValue="7") int days) { return service.overview(account,days); }
    @GetMapping("/users") public Object users(@RequestAttribute Account account, @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="0") int page) { return service.users(account,q,page); }
    @GetMapping("/users/{id}") public Object userDetail(@RequestAttribute Account account, @PathVariable Long id) { return service.userDetail(account,id); }
    @GetMapping("/mails") public Object mails(@RequestAttribute Account account, @RequestParam(defaultValue="") String q,
        @RequestParam(defaultValue="") String folder, @RequestParam(required=false) Long owner, @RequestParam(defaultValue="0") int page) { return service.mails(account,q,folder,owner,page); }
    @GetMapping("/audit") public Object audit(@RequestAttribute Account account, @RequestParam(defaultValue="0") int page) { return service.audit(account,page); }
    @PatchMapping("/users/{id}/ban") public Object ban(@RequestAttribute Account account, @PathVariable Long id, @Valid @RequestBody Ban body) {
        service.ban(account,id,body.banned,body.reason); return Map.of("ok",true);
    }
    @PostMapping("/mails/{id}/restore") public Object restore(@RequestAttribute Account account, @PathVariable Long id, @Valid @RequestBody Restore body) {
        service.restore(account,id,body.reason); return Map.of("ok",true);
    }
}
