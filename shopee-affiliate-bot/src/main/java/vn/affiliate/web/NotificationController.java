package vn.affiliate.web;

import vn.affiliate.notification.NotificationSettings;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@ConditionalOnWebApplication
@RequiredArgsConstructor
class NotificationController {
    private final NotificationSettings settings;


    @GetMapping("/notifications")
    String notifications(Model model) {
        model.addAttribute("channels", settings.views());
        return "notifications";
    }

    @PostMapping("/notifications/{channel}")
    String saveNotification(@PathVariable NotificationSettings.Channel channel,
                            @RequestParam(defaultValue = "false") boolean enabled,
                            @RequestParam(defaultValue = "") String recipient,
                            @RequestParam(defaultValue = "") String pageId,
                            @RequestParam(defaultValue = "") String token, RedirectAttributes flash) {
        try {
            settings.save(channel, enabled, recipient, pageId, token);
            flash.addFlashAttribute("message", "Đã lưu cấu hình " + channel.label() + ".");
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/notifications";
    }
}
