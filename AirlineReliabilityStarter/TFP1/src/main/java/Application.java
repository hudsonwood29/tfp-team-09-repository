import com.github.mvysny.vaadinboot.VaadinBoot;


  /*Starts the website. Click the green arrow next to main, then open
          http://localhost:8085 (the browser usually opens by itself).
*\

   */
public class Application {

    // AI helped me use Vaadin Boot, which starts a small web server
    // from main, so the project does not need Spring Boot or a package.
    public static void main(String[] args) throws Exception {
        // AI helped me train the delay model once at startup, so the
        // first search does not have to wait for it.
        DelayModel.shared();

        new VaadinBoot().run();
    }
}
