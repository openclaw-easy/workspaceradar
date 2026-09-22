/**
 * Connect screen -- the first thing an admin sees (Task 21, batch-3 plan).
 *
 * Zero-friction onboarding is a rule, not a preference (CLAUDE.md §8, rule 4): no email
 * capture, no card, no demo booking, gets between landing and the OAuth flow. The action below
 * is a plain link to `/oauth2/authorize`, not a button with a click handler, so it works
 * without JavaScript and middle-clicks correctly.
 *
 * The copy is reproduced verbatim from the task brief / CLAUDE.md §9 -- it is not this
 * component's place to improve on it. The objection answer concedes the true part first
 * ("Partly") before giving the concrete reason the console's answer misleads, and what the
 * console structurally cannot do (price a seat). It is a genuine heading and paragraph, not an
 * accordion -- hiding the answer behind a disclosure would be the opposite of answering it.
 *
 * No savings figure appears anywhere on this screen: the product's credibility rests on never
 * showing a number it cannot evidence, and nothing has been scanned yet.
 */
import "./Connect.css";

function Connect() {
  return (
    <main className="connect">
      <h1>Find the licences nobody is using</h1>

      <p>
        Connect your Google Workspace domain and see what your dormant seats cost. Usually under
        a minute. We only read: this app cannot remove a licence, and does not offer to.
      </p>

      <a className="connect__action" href="/oauth2/authorize">
        Connect Google Workspace
      </a>

      <h2>Can't I just use the Admin console?</h2>

      <p>
        Partly. The console shows last sign-in and will export a user list. What it won't tell
        you is whether someone has actually <em>used</em> Gmail or Drive since that sign-in — a
        mailbox left open on a phone keeps a login fresh for months — or what each idle seat
        costs, because the user list carries no price.
      </p>

      <p>
        This joins the two: real activity from the Reports API, against the licence each seat
        actually holds.
      </p>

      <h2>What we ask for</h2>

      <ul className="connect__scopes">
        <li>See your users and which org unit they sit in</li>
        <li>See which Workspace apps each user has actually used</li>
        <li>See which licence each user holds</li>
      </ul>

      <p>
        We never ask for the contents of Gmail, Drive or Calendar. We read; we don't delete —
        removing a licence is something you do in the Admin console, never here.
      </p>
    </main>
  );
}

export default Connect;
