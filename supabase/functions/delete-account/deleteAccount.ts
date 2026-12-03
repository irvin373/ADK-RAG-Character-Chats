// supabase/functions/delete-account/deleteAccount.ts
//
// Account deletion: private chat-images objects first, then the auth user
// (every user-owned table cascades from auth.users).
//
// Storage cleanup is best effort. If listing or removing fails the error is
// logged and the user is still deleted, so a storage hiccup can never leave
// someone unable to delete their account. A deleteUser failure propagates.

export interface DeleteAccountDeps {
  listImagePaths(userId: string): Promise<string[]>;
  removeImages(paths: string[]): Promise<void>;
  deleteUser(userId: string): Promise<void>;
  log(message: string): void;
}

export async function deleteAccount(
  deps: DeleteAccountDeps,
  userId: string,
): Promise<void> {
  try {
    const paths = await deps.listImagePaths(userId);
    if (paths.length > 0) await deps.removeImages(paths);
  } catch (e) {
    deps.log(
      `delete-account: storage cleanup failed, deleting user anyway: ${
        e instanceof Error ? e.message : String(e)
      }`,
    );
  }
  await deps.deleteUser(userId);
}
