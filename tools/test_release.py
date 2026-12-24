"""python tools/test_release.py"""
import unittest

import release


class ReleaseTest(unittest.TestCase):
    def test_paths_of_a_person_are_found(self):
        for path in (rb"C:\Users\ana\.cargo\registry", b"C:/Users/ana/x", b"/home/ana/.cargo", b"/Users/ana/x"):
            self.assertTrue(release.has_personal_path(b"\0error at " + path), path)

    def test_neutral_paths_pass(self):
        for path in (rb"cargo\registry\src", b"/rustc/90b3/library/std", b"videourl/src/lib.rs", b""):
            self.assertFalse(release.has_personal_path(path), path)

    def test_tag_must_match_the_version(self):
        self.assertEqual(release.problems("v" + release.version()), [])
        self.assertIn("expected", release.problems("v0.0.1")[0])


if __name__ == "__main__":
    unittest.main()
